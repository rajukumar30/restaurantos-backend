package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
class CheckoutCouponTest{
 private BigDecimal n(String s){return new BigDecimal(s);}
 private Coupon coupon(String type,String value,String min){return new Coupon(UUID.randomUUID(),"SAVE",type,n(value),n(min));}
 @Test void percentageAndFixedAreCalculatedOnServer(){
  assertEquals(n("12.34"),CheckoutServiceImpl.calculateDiscount(coupon("PERCENT","10","0"),n("123.49")));
  assertEquals(n("20.00"),CheckoutServiceImpl.calculateDiscount(coupon("FIXED","20","100"),n("100")));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.calculateDiscount(coupon("FIXED","20","100"),n("99")));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.calculateDiscount(coupon("PERCENT","100","0"),n("100")));
 }
 @Test void exactPaiseAllocationAcrossOrders(){
  var rows=List.of(new GrossOrder(UUID.randomUUID(),n("10.01")),new GrossOrder(UUID.randomUUID(),n("20.02")),new GrossOrder(UUID.randomUUID(),n("30.03")));
  var shares=CheckoutServiceImpl.allocateDiscount(rows,n("60.06"),n("7.19"));
  assertEquals(n("7.19"),shares.stream().reduce(BigDecimal.ZERO,BigDecimal::add));
  for(int i=0;i<rows.size();i++)assertTrue(shares.get(i).signum()>=0&&shares.get(i).compareTo(rows.get(i).amount())<=0);
 }
 @Test void firstVisitAndPerCustomerLimits(){
  var c=new Coupon(UUID.randomUUID(),"WELCOME","PERCENT",n("20"),n("0"),"NEW",1,n("150"),1);
  assertDoesNotThrow(()->CheckoutServiceImpl.checkEligibility(c,new CustomerHistory(0,false),0));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.checkEligibility(c,new CustomerHistory(1,false),0));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.checkEligibility(c,new CustomerHistory(0,true),0));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.checkEligibility(c,new CustomerHistory(0,false),1));
  assertEquals(n("150.00"),CheckoutServiceImpl.calculateDiscount(c,n("1000")));
  var repeat=new Coupon(UUID.randomUUID(),"REPEAT","FIXED",n("10"),n("0"),"RETURNING",3,null,5);
  assertDoesNotThrow(()->CheckoutServiceImpl.checkEligibility(repeat,new CustomerHistory(5,false),2));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.checkEligibility(repeat,new CustomerHistory(4,false),2));
  assertThrows(ResponseStatusException.class,()->CheckoutServiceImpl.checkEligibility(repeat,new CustomerHistory(5,false),3));
 }
}
