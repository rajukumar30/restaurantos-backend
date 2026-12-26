package com.restaurantos.modules.growth.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class PromotionAmounts {
 private PromotionAmounts(){}
 public static BigDecimal discount(String type,BigDecimal value,BigDecimal cap,BigDecimal subtotal){
  BigDecimal discount=("PERCENT".equals(type)?subtotal.multiply(value).divide(BigDecimal.valueOf(100),2,RoundingMode.DOWN):value).setScale(2,RoundingMode.DOWN);
  if(cap!=null)discount=discount.min(cap).setScale(2,RoundingMode.DOWN);
  return discount;
 }
}
