package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import com.restaurantos.modules.gst.GstAmounts;
import com.restaurantos.modules.orders.repository.CheckoutDao;
import com.restaurantos.modules.orders.service.CheckoutService;
import com.restaurantos.modules.orders.service.VisitBillingAccess;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.dto.RealtimeEvent;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.security.core.Authentication;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
@Service
public class CheckoutServiceImpl implements CheckoutService{
 private final CheckoutDao dao;private final VisitBillingAccess billingAccess;private final TenantAccessService access;private final TenantFeatureAccess features;private final RealtimeEventPublisher events;
 public CheckoutServiceImpl(CheckoutDao dao,VisitBillingAccess billingAccess,TenantAccessService access,TenantFeatureAccess features,RealtimeEventPublisher events){this.dao=dao;this.billingAccess=billingAccess;this.access=access;this.features=features;this.events=events;}
 private ResponseStatusException conflict(String s){return new ResponseStatusException(HttpStatus.CONFLICT,s);}
 private Scope scope(UUID tenant,UUID branch,UUID visit){return dao.scope(tenant,branch,visit).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Bill not found"));}
 private void notify(Scope s){events.publishBillingAfterCommit(new RealtimeEvent(UUID.randomUUID(),"BILL_CHANGED",s.tenant(),s.branch(),s.visit(),1,Instant.now(),Map.of("tableId",s.table().toString())));}
 private void begin(Scope s){var b=dao.bill(s);if(b.disputes()>0)throw conflict("An order is disputed. Staff must review it before payment.");if("PAYMENT_PENDING".equals(b.status()))return;if(!"OPEN".equals(b.status())||b.orderCount()==0||b.unfinished()!=0||b.due().signum()<=0)throw conflict("All orders must be served and an outstanding balance must exist before checkout.");if(dao.hasPendingReview(s))throw conflict("Resolve pending order reviews before starting checkout.");if(addGst(s))b=dao.bill(s);dao.begin(s,b);notify(s);}
 // Tax is worked out once on the discounted bill, then shared across its orders so payments still match each order.
 private boolean addGst(Scope s){
  var profile=dao.gst(s).filter(p->p.taxAdded()).orElse(null);if(profile==null)return false;
  var rows=dao.untaxedOrders(s);var taxable=rows.stream().map(GrossOrder::amount).reduce(BigDecimal.ZERO,BigDecimal::add);
  if(taxable.signum()==0)return false;
  var shares=allocateDiscount(rows,taxable,GstAmounts.rupees(GstAmounts.added(GstAmounts.paise(taxable),profile.rate()).tax()));
  for(int i=0;i<rows.size();i++)dao.addGst(s,rows.get(i).orderId(),shares.get(i));
  return true;
 }
 @Transactional(readOnly=true)
 public Detail guestVisit(Scope s){features.require(s.tenant(),"GUEST_ORDERING");return dao.detail(s);}
 @Transactional(readOnly=true)
 public Page page(UUID tenant,UUID branch,String filter,String search,int page,int size,Authentication auth){billingAccess.requireCheckoutOperator(tenant,branch,auth);if(!Set.of("all","pending","paid").contains(filter)||search.length()>100||page<1||page>100000||size<1||size>50)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid bill filters");return dao.page(tenant,branch,filter,search.trim(),page,size);}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Detail detail(UUID tenant,UUID branch,UUID visit,Authentication auth){billingAccess.requireCheckoutOperator(tenant,branch,auth);return dao.detail(scope(tenant,branch,visit));}
 @Transactional
 public Detail change(UUID tenant,UUID branch,UUID visit,boolean start,Authentication auth){UUID actor=start?billingAccess.requireCheckoutOperator(tenant,branch,auth):billingAccess.requireStaff(tenant,branch,auth);var s=scope(tenant,branch,visit);dao.lock(s);if(start)return beginRequested(s,actor,null);else{if(!"PAYMENT_PENDING".equals(dao.bill(s).status()))throw conflict("Bill is not awaiting payment");dao.releaseGst(s);dao.releaseCoupon(s);dao.resume(s);notify(s);}return dao.detail(s);}
 private Detail beginRequested(Scope s,UUID actor,UUID session){
  var b=dao.bill(s);if(!"OPEN".equals(b.status())){begin(s);return dao.detail(s);}
  if(b.paid().signum()>0){begin(s);return dao.detail(s);}
  if(b.couponRevision()>0){
   if(b.selectedCoupon()!=null)return applyCoupon(s,actor,dao.selectedSession(s),b.selectedCoupon());
   begin(s);return dao.detail(s);
  }
  var requests=dao.requestedCoupons(s);if(requests==null||requests.isEmpty()){begin(s);return dao.detail(s);}
  var codes=requests;
  if(codes.size()!=1)throw conflict("Multiple guest coupons requested. Choose one or ask staff to start without a coupon.");
  return applyCoupon(s,actor,session,codes.getFirst(),null);
 }
 @Transactional public Detail guestCheckout(Scope s,UUID session){return guestCheckout(s,session,null);}
 @Transactional public Detail guestCheckout(Scope s,UUID session,Long revision){features.require(s.tenant(),"GUEST_ORDERING");dao.lock(s);if(revision!=null && dao.bill(s).couponRevision()!=revision)throw conflict("Another guest changed the coupon. Refresh and review the bill.");return beginRequested(s,null,session);}
 @Transactional public Detail beginWithoutCoupon(UUID tenant,UUID branch,UUID visit,Authentication auth){billingAccess.requireStaff(tenant,branch,auth);var s=scope(tenant,branch,visit);dao.lock(s);begin(s);return dao.detail(s);}
 @Transactional public Detail selectCoupon(Scope s,UUID session,CouponSelection selection){
  features.require(s.tenant(),"GUEST_ORDERING");
  dao.lock(s);
  if(selection.code()!=null && dao.lockCoupon(s,selection.code()).isEmpty())
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon is unavailable or expired.");
  if(dao.selectCoupon(s,session,selection)!=1)
   throw conflict("The table selection or checkout status changed. Refresh the bill before choosing again.");
  notify(s);
  return dao.detail(s);
 }
 @Transactional public Detail guestCoupon(Scope s,UUID session,String code){features.require(s.tenant(),"GUEST_ORDERING");dao.lock(s);return applyCoupon(s,null,session,code);}
 static void checkEligibility(Coupon c,CustomerHistory history,long uses){
  if(("NEW".equals(c.eligibility())&&(history.paidVisits()>0||history.newOfferReserved()))||("RETURNING".equals(c.eligibility())&&history.paidVisits()<c.minimumPriorVisits())||(c.perCustomerLimit()!=null&&uses>=c.perCustomerLimit()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon eligibility or customer usage limit not met.");
 }
 static BigDecimal calculateDiscount(Coupon c,BigDecimal subtotal){
  if(subtotal.compareTo(new BigDecimal("9999999999.99"))>0)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Bill amount exceeds supported limit.");
  if(subtotal.compareTo(c.minimum())<0)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Minimum bill amount not met.");
  BigDecimal discount=com.restaurantos.modules.growth.service.PromotionAmounts.discount(c.type(),c.value(),c.maxDiscount(),subtotal);
  // Zero-balance settlement requires a separate audited workflow; never bypass payment confirmation.
  if(discount.signum()<=0||discount.compareTo(subtotal)>=0)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon must leave a positive payable amount.");
  return discount;
 }
 static List<BigDecimal> allocateDiscount(List<GrossOrder> rows,BigDecimal subtotal,BigDecimal discount){
  var result=new ArrayList<BigDecimal>();BigDecimal gross=subtotal,left=discount;
  for(var row:rows){BigDecimal share=gross.signum()==0?BigDecimal.ZERO:row.amount().compareTo(gross)==0?left:left.multiply(row.amount()).divide(gross,2,RoundingMode.DOWN);
   result.add(share);gross=gross.subtract(row.amount());left=left.subtract(share);}
  if(gross.signum()!=0||left.signum()!=0)throw new IllegalStateException("Discount allocation inconsistent");
  return result;
 }
 @Transactional
 public Detail beginWithCoupon(UUID tenant,UUID visit,CouponRequest r,Authentication auth){
  UUID actor=billingAccess.requireStaff(tenant,r.branchId(),auth);var s=scope(tenant,r.branchId(),visit);dao.lock(s);return applyCoupon(s,actor,null,r.code());
 }
 private Detail applyCoupon(Scope s,UUID actor,UUID session,String rawCode){return applyCoupon(s,actor,session,rawCode,session);}
 private Detail applyCoupon(Scope s,UUID actor,UUID session,String rawCode,UUID claimantSession){var b=dao.bill(s);
  String code=rawCode.trim().toUpperCase(Locale.ROOT);
  if("PAYMENT_PENDING".equals(b.status())){var existing=dao.discount(s);if(existing!=null&&existing.code().equals(code))return dao.detail(s);throw conflict("Checkout already started. Reopen it before changing the discount.");}
  if(!"OPEN".equals(b.status())||b.disputes()>0||b.unfinished()!=0||b.orderCount()==0||b.paid().signum()!=0||b.due().signum()<=0)throw conflict("Only an undisputed, fully served, unpaid visit can use a coupon.");
  var c=dao.lockCoupon(s,code).orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon is unavailable or expired."));
  boolean restricted=!"ALL".equals(c.eligibility())||c.perCustomerLimit()!=null;
  String phone=restricted?dao.customerPhone(s,code,claimantSession):null;
  if(restricted&&phone==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"This coupon requires one requesting contact. Ask the guest to choose it from their verified table session.");
  if(restricted){dao.lockCustomer(s,phone);var history=dao.customerHistory(s,phone);long uses=c.perCustomerLimit()==null?0:dao.customerUses(s,c.id(),phone);checkEligibility(c,history,uses);}
  var rows=dao.grossOrders(s);var gross=rows.stream().map(GrossOrder::amount).reduce(BigDecimal.ZERO,BigDecimal::add);
  if(rows.size()!=b.orderCount()||gross.compareTo(b.total())!=0)throw conflict("Bill changed. Refresh and try again.");
  var discount=calculateDiscount(c,gross);var shares=allocateDiscount(rows,gross,discount);
  if(phone==null&&session==null)dao.reserve(s,c,gross,discount,actor);else dao.reserveGuest(s,c,gross,discount,actor,session,phone);
  for(int i=0;i<rows.size();i++)if(shares.get(i).signum()>0)dao.discountOrder(s,rows.get(i).orderId(),shares.get(i));
  begin(s);return dao.detail(s);
 }
 @Transactional
 public Detail confirm(UUID tenant,UUID visit,Confirm r,Authentication auth){
  UUID actor=billingAccess.requireCheckoutOperator(tenant,r.branchId(),auth);var s=scope(tenant,r.branchId(),visit);dao.lock(s);
  String method=r.method().trim().toUpperCase(Locale.ROOT),ref=r.reference()==null||r.reference().isBlank()?null:r.reference().trim().toUpperCase(Locale.ROOT);
  validateTender(method,ref);
  var old=dao.replay(s,r.paymentKey());if(old.isPresent()){var p=old.get();if(p.get("prepaid_order_id")!=null||!visit.equals(p.get("visit_id"))||!Objects.equals(p.get("provider"),"MANUAL_"+method)||!Objects.equals(p.get("provider_order_id"),ref)||((BigDecimal)p.get("amount")).compareTo(r.amount())!=0)throw conflict("Payment key already used");return dao.detail(s);}
  var b=dao.bill(s);if(b.disputes()>0)throw conflict("Resolve disputed orders before confirming payment.");var frozen=dao.frozen(s);
  if(!"PAYMENT_PENDING".equals(b.status())||b.unfinished()!=0||b.due().signum()<=0||frozen==null||frozen.compareTo(b.due())!=0||b.due().compareTo(r.amount())!=0)throw conflict("The bill amount or status changed. Refresh before collecting payment.");
  if(dao.referenceUsed(s,method,ref))throw conflict("This transaction reference has already been recorded.");
  var allocations=dao.allocations(s);if(allocations.stream().anyMatch(a->a.due().signum()<0)||allocations.stream().map(Allocation::due).reduce(BigDecimal.ZERO,BigDecimal::add).compareTo(b.due())!=0)throw conflict("Payment balances changed. Refresh before collecting.");
  try{dao.record(s,r.paymentKey(),method,ref,r.amount(),actor);}
  catch(org.springframework.dao.DuplicateKeyException duplicate){throw conflict("This payment key or transaction reference has already been recorded. Refresh the bill.");}
  boolean first=true;
  for(var a:allocations)if(a.due().signum()>0){dao.allocate(s,a,method,first?ref:null,actor);first=false;}
  dao.redeemCoupon(s);dao.settle(s);dao.issueInvoice(s);notify(s);return dao.detail(s);
 }
 private void validateTender(String method,String ref){
  if(!Set.of("CASH","UPI","CARD").contains(method)||(!"CASH".equals(method)&&ref==null))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose cash or enter a verified UPI or card transaction reference.");
 }
 @Transactional
 public Detail confirmRound(UUID tenant,UUID visit,UUID order,Confirm request,Authentication auth){
  UUID actor=billingAccess.requireCheckoutOperator(tenant,request.branchId(),auth);
  var s=scope(tenant,request.branchId(),visit);
  dao.lock(s);
  String method=request.method().trim().toUpperCase(Locale.ROOT);
  String ref=request.reference()==null||request.reference().isBlank()?null:request.reference().trim().toUpperCase(Locale.ROOT);
  validateTender(method,ref);
  var recorded=dao.replay(s,request.paymentKey());
  if(recorded.isPresent()){
   var payment=recorded.get();
   if(!visit.equals(payment.get("visit_id"))||!order.equals(payment.get("prepaid_order_id"))
    ||!Objects.equals(payment.get("provider"),"MANUAL_"+method)
    ||!Objects.equals(payment.get("provider_order_id"),ref)
    ||((BigDecimal)payment.get("amount")).compareTo(request.amount())!=0)
    throw conflict("Payment key already used");
   return dao.detail(s);
  }
  var b=dao.bill(s);
  if(!"OPEN".equals(b.status())||b.disputes()>0)
   throw conflict("Payment requires an open visit with no unresolved disputes.");
  var round=dao.lockPendingRound(s,order).orElseThrow(()->conflict("This order is no longer awaiting payment."));
  if(round.due().compareTo(request.amount())!=0)
   throw conflict("The order amount changed. Refresh before collecting payment.");
  if(dao.referenceUsed(s,method,ref))throw conflict("This transaction reference has already been recorded.");
  try{dao.record(s,request.paymentKey(),method,ref,round.due(),actor,order);}
  catch(org.springframework.dao.DuplicateKeyException duplicate){throw conflict("Payment was already recorded. Refresh the bill.");}
  dao.allocate(s,round,method,ref,actor);
  if(!dao.releaseRound(s,order))throw conflict("The order changed. Refresh the bill.");
  events.publishAfterCommit(new RealtimeEvent(UUID.randomUUID(),"ORDER_STATUS_CHANGED",s.tenant(),s.branch(),order,1,
   Instant.now(),Map.of("tableId",s.table().toString())));
  notify(s);
  return dao.detail(s);
 }
 @Transactional
 public Detail finishPaidVisit(UUID tenant,UUID branch,UUID visit,Authentication auth){
  billingAccess.requireCheckoutOperator(tenant,branch,auth);
  var s=scope(tenant,branch,visit);
  dao.lock(s);
  var b=dao.bill(s);
  if(Set.of("PAID","CLOSED").contains(b.status()))return dao.detail(s);
  if(!"OPEN".equals(b.status())||b.disputes()>0||b.unfinished()!=0||b.orderCount()==0
   ||b.total().signum()<=0||b.total().compareTo(b.paid())!=0||dao.hasPendingReview(s))
   throw conflict("All orders must be served and fully paid before finishing the visit.");
  var allocations=dao.allocations(s);
  if(allocations.size()!=b.orderCount()||allocations.stream().anyMatch(a->a.due().signum()!=0))
   throw conflict("Payment balances changed. Refresh the bill.");
  dao.begin(s,b);
  dao.settle(s);
  dao.issueInvoice(s);
  notify(s);
  return dao.detail(s);
 }
 @Transactional
 public Detail report(Scope s,UUID session,Report r){
  features.require(s.tenant(),"GUEST_ORDERING");dao.lock(s);var b=dao.bill(s);
  if(!Set.of("OPEN","PAYMENT_PENDING").contains(b.status()))throw conflict("Visit already settled. Ask staff about a refund or correction.");
  if(!dao.report(s,session,r.orderNumber().trim(),r.reason().trim()))throw conflict("Order does not belong to this visit or is cancelled.");
  notify(s);return dao.detail(s);
 }
 @Transactional
 public Detail resolve(UUID tenant,UUID visit,UUID dispute,Resolve r,Authentication auth){
  UUID actor=billingAccess.requireStaff(tenant,r.branchId(),auth);access.requirePermission(auth,tenant,r.branchId(),"staff:manage");
  var s=scope(tenant,r.branchId(),visit);dao.lock(s);var b=dao.bill(s);
  if(!Set.of("OPEN","PAYMENT_PENDING").contains(b.status()))throw conflict("Settled bills require a separate refund process.");
  UUID order=dao.disputedOrder(s,dispute).orElseThrow(()->conflict("Dispute is no longer open."));
  String action=r.action().trim().toUpperCase(Locale.ROOT);
  if("VOID".equals(action)){
   if(!"OPEN".equals(b.status()))throw conflict("Verify no transfer is in progress, then reopen checkout before voiding an order.");
   if(!dao.voidUnpaidOrder(s,order))throw conflict("An already-paid order cannot be voided here.");
   dao.resolve(s,dispute,actor,"VOIDED",r.reason().trim());
   events.publishAfterCommit(new RealtimeEvent(UUID.randomUUID(),"ORDER_STATUS_CHANGED",s.tenant(),s.branch(),order,1,Instant.now(),Map.of("tableId",s.table().toString())));
  }else if("KEEP".equals(action)){dao.resolve(s,dispute,actor,"REJECTED",r.reason().trim());}
  else throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose VOID or KEEP.");
  notify(s);return dao.detail(s);
 }
 @Transactional
 public Merchant merchant(UUID tenant,UUID branch,Merchant update,Authentication auth){
  billingAccess.requireStaff(tenant,branch,auth);if(update==null)return dao.merchant(tenant,branch);
  if(!access.hasTenantWidePermission(auth,tenant,"staff:manage"))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
  String upi=update.upiId()==null?"":update.upiId().trim(),name=update.merchantName()==null?"":update.merchantName().trim();
  if(!upi.isEmpty()&&(!upi.matches("[A-Za-z0-9._-]{2,100}@[A-Za-z0-9.-]{2,50}")||name.isBlank()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter a valid merchant UPI ID and name.");
  var m=new Merchant(upi.isEmpty()?null:upi,name.isEmpty()?null:name,update.payBeforePreparation());dao.merchant(tenant,branch,m);return dao.merchant(tenant,branch);
 }
}
