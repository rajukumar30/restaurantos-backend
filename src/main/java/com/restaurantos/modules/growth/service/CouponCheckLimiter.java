package com.restaurantos.modules.growth.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

/** Per-process, bounded before QR lookup. Do not use untrusted forwarded headers. */
@Component
public class CouponCheckLimiter {
 private long minute=Long.MIN_VALUE;
 private final Map<String,Integer> attempts=new HashMap<>();
 public synchronized void check(String peer){
  long now=System.nanoTime()/60_000_000_000L;
  if(minute!=now){attempts.clear();minute=now;}
  int count=attempts.getOrDefault(peer,0);
  if(count>=120 || (count==0 && attempts.size()>=8192))
   throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Too many coupon checks. Try again in a minute.");
  attempts.put(peer,count+1);
 }
}
