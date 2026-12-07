package com.restaurantos.modules.auth.dto;
import java.util.UUID;
public record TenantMembership(UUID tenantId,String tenantName,String roles,String subdomain){
 public TenantMembership(UUID tenantId,String tenantName,String roles){this(tenantId,tenantName,roles,null);}
}
