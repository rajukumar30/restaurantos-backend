package com.restaurantos.common.validation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class InputRulesTest{
 @Test void validatesIndianMobileLengthAndPrefix(){
  assertTrue("9876543210".matches(InputRules.INDIA_MOBILE));assertTrue("+919876543210".matches(InputRules.INDIA_MOBILE));
  for(String bad:new String[]{"1234567890","987654321","98765432101","+9198765432100","98765abcde","98765 43210","+449876543210"})assertFalse(bad.matches(InputRules.INDIA_MOBILE));
  assertTrue("".matches(InputRules.OPTIONAL_INDIA_MOBILE));assertFalse("".matches(InputRules.INDIA_MOBILE));
 }
 @Test void namesAreNotSqlKeywordBlacklisted(){
  assertTrue("O'Neil's Select Café".matches(InputRules.SINGLE_LINE));assertFalse("Name\u0000".matches(InputRules.SINGLE_LINE));assertFalse("Name\nOther".matches(InputRules.SINGLE_LINE));
 }
}
