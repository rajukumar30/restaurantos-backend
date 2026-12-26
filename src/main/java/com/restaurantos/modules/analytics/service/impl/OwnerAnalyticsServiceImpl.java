package com.restaurantos.modules.analytics.service.impl;
import com.restaurantos.modules.analytics.dto.OwnerAnalyticsDto.Report;
import com.restaurantos.modules.analytics.repository.OwnerAnalyticsDao;
import com.restaurantos.modules.analytics.service.OwnerAnalyticsService;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
@Service
public class OwnerAnalyticsServiceImpl implements OwnerAnalyticsService{
 private final OwnerAnalyticsDao dao;private final TenantAccessService access;private final GrowthDao owners;private final TenantFeatureAccess features;
 public OwnerAnalyticsServiceImpl(OwnerAnalyticsDao dao,TenantAccessService access,GrowthDao owners,TenantFeatureAccess features){this.dao=dao;this.access=access;this.owners=owners;this.features=features;}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Report report(UUID tenant,UUID branch,Integer days,LocalDate from,LocalDate to,Authentication auth){
  if(auth==null||!(auth.getPrincipal() instanceof UUID user))throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Login required");
  if(!owners.owner(tenant,user))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Restaurant owner access required");
  access.requireBranchInTenant(tenant,branch);features.require(tenant,"OWNER_ANALYTICS");
  ZoneId zone=ZoneId.of(dao.timezone(tenant,branch));LocalDate today=LocalDate.now(zone);
  if(from==null&&to==null){int n=days==null?7:days;if(n<1||n>366)throw invalid();to=today;from=today.minusDays(n-1);}
  else if(from==null||to==null||days!=null)throw invalid();
  if(from.isAfter(to)||to.isAfter(today)||ChronoUnit.DAYS.between(from,to)>365||from.isBefore(LocalDate.of(2000,1,1)))throw invalid();
  return dao.report(tenant,branch,from,to,zone);
 }
 private ResponseStatusException invalid(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose a valid date range of at most 366 days, ending no later than today.");}
}
