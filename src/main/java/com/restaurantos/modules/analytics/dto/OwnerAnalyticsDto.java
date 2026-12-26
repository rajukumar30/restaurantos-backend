package com.restaurantos.modules.analytics.dto;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
public final class OwnerAnalyticsDto {
 private OwnerAnalyticsDto(){}
 public record Daily(LocalDate day,long orders,long cancelled,BigDecimal orderValue,BigDecimal collected){}
 public record Hour(int hour,long orders){}
 public record Dish(String name,long quantity,BigDecimal orderValue){}
 public record Method(String method,BigDecimal collected){}
 public record Report(LocalDate from,LocalDate to,String timezone,long orders,long cancelled,BigDecimal orderValue,BigDecimal collected,List<Daily> daily,List<Hour> hours,List<Dish> topDishes,List<Method> paymentMethods){}
}
