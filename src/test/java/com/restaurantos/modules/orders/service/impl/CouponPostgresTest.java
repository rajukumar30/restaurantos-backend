package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.service.VisitBillingAccess;

import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.growth.repository.GuestOffersDao;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import com.restaurantos.modules.orders.repository.CheckoutDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="ORVILO_TEST_DATABASE",matches="jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class CouponPostgresTest {
 private final UUID tenant=UUID.randomUUID(), branch=UUID.randomUUID(), actor=UUID.randomUUID();
 private final Authentication auth=mock(Authentication.class);
 private JdbcTemplate jdbc;
 private TransactionTemplate tx;
 private CheckoutServiceImpl checkout;

 @BeforeAll static void migrate(){
  Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test").load().migrate();
 }
 @BeforeEach void setup(){
  var source=new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test");
  jdbc=new JdbcTemplate(source);
  tx=new TransactionTemplate(new DataSourceTransactionManager(source));
  var access=mock(TenantAccessService.class);
  var billing=mock(StaffBillingDao.class);
  when(access.requirePermission(auth,tenant,branch,"payments:read")).thenReturn(actor);
  when(billing.cashier(tenant,branch,actor)).thenReturn(true);
  var features=mock(TenantFeatureAccess.class);
  checkout=new CheckoutServiceImpl(new CheckoutDao(jdbc),new VisitBillingAccess(access,billing,features),access,features,mock(RealtimeEventPublisher.class));
  jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Fixture',?,?)",tenant,tenant.toString(),tenant.toString());
  jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Test','A')",branch,tenant);
  jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Fixture',?,'disabled')",actor,actor+"@example.invalid");
 }

 private void offer(String code,Integer capacity,Integer perContact,String eligibility){
  jdbc.update("""
   INSERT INTO restaurant_promotions(id,tenant_id,branch_id,code,discount_type,discount_value,starts_at,ends_at,
   usage_limit,per_customer_limit,customer_eligibility,public_offer)
   VALUES(gen_random_uuid(),?,?,?,'FIXED',10,now()-interval '1 day',now()+interval '1 day',?,?,?,true)
   """,tenant,branch,code,capacity,perContact,eligibility);
 }

 private UUID visit(String code){
  var table=UUID.randomUUID();var visit=UUID.randomUUID();
  jdbc.update("INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token) VALUES(?,?,?,?,'Table',?)",
    table,tenant,branch,table.toString().substring(0,20),table.toString());
  jdbc.update("INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number) VALUES(?,?,?,?,?)",visit,tenant,branch,table,visit.toString());
  jdbc.update("""
   INSERT INTO restaurant_orders(tenant_id,branch_id,table_id,table_visit_id,order_number,status,total_amount,customer_phone,requested_coupon)
   VALUES(?,?,?,?,'O1' || left(gen_random_uuid()::text,12),'SERVED',99.99,'+919000000001',?)
   """,tenant,branch,table,visit,code);
  return visit;
 }

 private Detail apply(UUID visit,String code){
  return tx.execute(status->checkout.beginWithCoupon(tenant,visit,new CouponRequest(branch,code),auth));
 }

 private void race(String first,String second) throws Exception {
  var visits=List.of(visit(first),visit(second));
  var codes=List.of(first,second);
  var gate=new CyclicBarrier(2);
  try(var pool=Executors.newFixedThreadPool(2)){
   var attempts=java.util.stream.IntStream.range(0,2).mapToObj(i->pool.submit(()->{
    gate.await(5,TimeUnit.SECONDS);
    try{apply(visits.get(i),codes.get(i));return 1;}
    catch(ResponseStatusException e){assertEquals(400,e.getStatusCode().value());return 0;}
   })).toList();
   assertEquals(1,attempts.get(0).get(10,TimeUnit.SECONDS)+attempts.get(1).get(10,TimeUnit.SECONDS));
  }
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM checkout_promotion_redemptions WHERE tenant_id=? AND status='RESERVED'",Integer.class,tenant));
 }
 @Test void concurrentFinalSlot() throws Exception {offer("LAST",1,null,"ALL");race("LAST","LAST");}
 @Test void concurrentFinalContactUse() throws Exception {offer("LIMIT",null,1,"ALL");race("LIMIT","LIMIT");}
 @Test void competingFirstVisitOffers() throws Exception {offer("ONE",null,null,"NEW");offer("TWO",null,null,"NEW");race("ONE","TWO");}

 @Test void reservationRollbackReopenAndSettlement() throws Exception {
  offer("BILL",1,null,"ALL");var visit=visit("BILL");
  tx.executeWithoutResult(status->{apply(visit,"BILL");status.setRollbackOnly();});
  assertEquals("OPEN",jdbc.queryForObject("SELECT status FROM table_visits WHERE id=?",String.class,visit));
  assertEquals(new BigDecimal("89.99"),apply(visit,"BILL").bill().due());
  assertEquals(new BigDecimal("89.99"),apply(visit,"BILL").bill().due());
  var reopened=tx.execute(status->checkout.change(tenant,branch,visit,false,auth));
  assertEquals(new BigDecimal("99.99"),reopened.bill().due());
  apply(visit,"BILL");
  var payment=new Confirm(branch,UUID.randomUUID(),new BigDecimal("89.99"),"CASH",null);
  for(int retry=0;retry<2;retry++)
   assertEquals("PAID",tx.execute(status->checkout.confirm(tenant,visit,payment,auth)).bill().status());
  var receipt=new com.restaurantos.modules.orders.repository.BillReceiptDao(jdbc);
  assertTrue(receipt.hasConfirmedPayment(tenant,branch,visit));
  var receiptData=new com.restaurantos.modules.orders.repository.BillReceiptDao.ReceiptData(visit,"fixture","table",tenant,branch);
  byte[] pdf=new BillReceiptRenderer().render("fixture","table",receipt.items(receiptData),receipt.total(receiptData));
  try(var document=org.apache.pdfbox.Loader.loadPDF(pdf)){
   String printed=new org.apache.pdfbox.text.PDFTextStripper().getText(document);
   assertTrue(printed.contains("Coupon BILL - INR 10.00"));
   assertTrue(printed.contains("TOTAL PAID: INR 89.99"));
  }
  var directory=new GrowthDao(jdbc).customers(tenant,0,"").items();
  assertEquals(1,directory.size());
  assertEquals(1,directory.getFirst().paidVisits());
  assertFalse(directory.getFirst().maskedPhone().contains("9000000001"));
  var summary=new GrowthDao(jdbc).promotions(tenant).getFirst();
  assertEquals(1L,summary.get("redeemed"));assertEquals(1L,summary.get("released"));
  assertEquals(0L,summary.get("reserved"));assertEquals(new BigDecimal("10.00"),summary.get("spend"));
 }
 @Test void twoDevicesCannotOverwriteOrCheckoutAStaleSelection(){
  offer("TABLE",null,null,"ALL");UUID visit=visit("TABLE");
  var scope=new CheckoutDao(jdbc).scope(tenant,branch,visit).orElseThrow();
  var session=UUID.randomUUID();
  jdbc.update("INSERT INTO dining_sessions(id,visit_id,token_hash,expires_at) VALUES(?,?,repeat('a',64),now()+interval '1 hour')",session,visit);
  var selected=tx.execute(st->checkout.selectCoupon(scope,session,new CouponSelection(0L,"TABLE")));
  assertEquals("TABLE",selected.bill().selectedCoupon());
  assertThrows(ResponseStatusException.class,()->tx.execute(st->checkout.selectCoupon(scope,session,new CouponSelection(0L,null))));
  assertThrows(ResponseStatusException.class,()->tx.execute(st->checkout.guestCheckout(scope,session,0L)));
  tx.execute(st->checkout.selectCoupon(scope,session,new CouponSelection(1L,null)));
  var bill=tx.execute(st->checkout.guestCheckout(scope,session,2L));
  assertNull(bill.discount());
  assertEquals(new BigDecimal("99.99"),bill.bill().due());
  assertThrows(ResponseStatusException.class,()->tx.execute(st->checkout.selectCoupon(scope,session,new CouponSelection(2L,"TABLE"))));
 }
 @Test void cashierCannotPickAnArbitraryContact(){
  offer("CONTACT",null,1,"ALL");UUID visit=visit("CONTACT");
  jdbc.update("""
   INSERT INTO restaurant_orders(tenant_id,branch_id,table_id,table_visit_id,order_number,status,total_amount,customer_phone,requested_coupon)
   SELECT tenant_id,branch_id,table_id,id,'SECOND','SERVED',50,'+919000000002','CONTACT' FROM table_visits WHERE id=?
   """,visit);
  assertThrows(ResponseStatusException.class,()->apply(visit,"CONTACT"));
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM checkout_promotion_redemptions WHERE visit_id=?",Integer.class,visit));
 }
 @Test void invoiceTotalsIncludeUnpaidHistoryBeyondTheDisplayLimit(){
  UUID plan=UUID.randomUUID(),subscription=UUID.randomUUID();
  jdbc.update("INSERT INTO platform_subscription_plans(id,name,monthly_price_paise,annual_price_paise) VALUES(?,?,1000,10000)",plan,plan.toString());
  jdbc.update("INSERT INTO platform_restaurant_subscriptions(id,tenant_id,plan_id,billing_cycle,starts_on) VALUES(?,?,?,'MONTHLY',current_date-250)",subscription,tenant,plan);
  jdbc.update("""
   INSERT INTO platform_subscription_invoices(tenant_id,subscription_id,period_start,period_end,due_on,amount_paise)
   SELECT ?,?,current_date-d,current_date-d,current_date-d,1200 FROM generate_series(0,200) d
   """,tenant,subscription);
  var invoices=new com.restaurantos.modules.platform.repository.PlatformInvoiceDao(jdbc);
  assertEquals(200,invoices.list(tenant).size());
  var balance=invoices.balance(tenant,java.time.LocalDate.now(java.time.ZoneOffset.UTC));
  assertEquals(new BigDecimal("241200"),balance.unpaid());
  assertEquals(new BigDecimal("240000"),balance.overdue());
  assertEquals(1,balance.dueSoon());
 }
 @Test void branchScopeAndClockBoundaries(){
  offer("LUNCH",null,null,"ALL");var offers=new GuestOffersDao(jdbc);
  var other=UUID.randomUUID();
  jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Other','B')",other,tenant);
  assertTrue(offers.check(tenant,branch,"LUNCH").isPresent());
  assertTrue(offers.check(tenant,other,"LUNCH").isEmpty());
  assertTrue(offers.list(UUID.randomUUID(),branch).isEmpty());
  for(var input:List.of("2026-11-30 13:59","2026-11-30 17:00","2026-12-01 14:00","2026-11-30 14:00")){
   boolean open=jdbc.queryForObject("SELECT promotion_window_open(1,'14:00','17:00',?::timestamp)",Boolean.class,input);
   assertEquals(input.equals("2026-11-30 14:00"),open);
  }
 }
}
