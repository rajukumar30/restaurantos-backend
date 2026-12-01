package com.restaurantos.modules.growth.service.impl;
import com.restaurantos.modules.growth.dto.GrowthDto.*;
import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.growth.service.GrowthService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.*;
@Service
public class GrowthServiceImpl implements GrowthService {
 private final GrowthDao dao;
 private final com.restaurantos.modules.platform.TenantFeatureAccess features;
 public GrowthServiceImpl(GrowthDao dao,com.restaurantos.modules.platform.TenantFeatureAccess features){this.dao=dao;this.features=features;}
 private void owner(Authentication auth,UUID tenantId){
  if(auth==null||!(auth.getPrincipal() instanceof UUID userId))
   throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Login required");
  if(!dao.owner(tenantId,userId))
   throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Restaurant owner access required");
 }
 @Transactional(readOnly=true)
 public List<Map<String,Object>> feedback(UUID tenantId,Authentication auth){
  owner(auth,tenantId);return dao.feedback(tenantId);
 }
 @Transactional
 public Map<String,Object> reply(UUID tenantId,UUID feedbackId,ReplyRequest req,Authentication auth){
  owner(auth,tenantId);
  if(dao.reply(tenantId,feedbackId,req.message().trim())==0)
   throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Feedback not found");
  return Map.of("id",feedbackId);
 }
 @Transactional(readOnly=true)
 public List<Map<String,Object>> promotions(UUID tenantId,Authentication auth){
  owner(auth,tenantId);features.require(tenantId,"GUEST_ORDERING");return dao.promotions(tenantId);
 }
 @Transactional
 public Map<String,Object> createPromotion(UUID tenantId,PromotionRequest req,Authentication auth){
  owner(auth,tenantId);features.require(tenantId,"GUEST_ORDERING");
  if(!Set.of("PERCENT","FIXED").contains(req.discountType())||
   ("PERCENT".equals(req.discountType())&&req.discountValue().compareTo(BigDecimal.valueOf(100))>0)||
   !req.endsAt().isAfter(req.startsAt()))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid promotion rules");
  if((req.localStart()==null)!=(req.localEnd()==null) ||
     (req.localStart()!=null && !req.localStart().isBefore(req.localEnd())))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose a start and later end time on the same day");
  if(req.branchId()!=null && !dao.activeBranch(tenantId,req.branchId()))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose an active branch in this restaurant");
  UUID id=UUID.randomUUID();
  try{dao.create(id,tenantId,req);dao.audit(tenantId,id,(UUID)auth.getPrincipal(),"CREATED");}
  catch(org.springframework.dao.DuplicateKeyException e){
   throw new ResponseStatusException(HttpStatus.CONFLICT,"Coupon code already exists for this restaurant");
  }
  return Map.of("id",id);
 }
 @Transactional
 public Map<String,Object> updatePromotion(UUID tenantId,UUID promotionId,PromotionStatusRequest req,Authentication auth){
  owner(auth,tenantId);features.require(tenantId,"GUEST_ORDERING");
  if(dao.setActive(tenantId,promotionId,req.active())==0)
   throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Promotion not found");
  dao.audit(tenantId,promotionId,(UUID)auth.getPrincipal(),req.active()?"ENABLED":"DISABLED");
  return Map.of("id",promotionId);
 }
 @Transactional(readOnly=true)
 public CustomerDirectory customers(UUID tenantId,int page,String search,Authentication auth){
  owner(auth,tenantId);features.require(tenantId,"OWNER_ANALYTICS");
  if(page<0||page>200||search==null||search.length()>80)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid customer filters");
  return dao.customers(tenantId,page,search.strip());
 }
}
