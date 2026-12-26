package com.restaurantos.common.validation;
/** Indian launch market. Accept legacy national numbers or the +91 international form. */
public final class InputRules {
 private InputRules(){}
 public static final String INDIA_MOBILE="(?:\\+91)?[6-9][0-9]{9}";
 public static final String OPTIONAL_INDIA_MOBILE="(?:|"+INDIA_MOBILE+")";
 public static final String OPTIONAL_INDIA_CONTACT="(?:|(?:\\+91)?[1-9][0-9]{9})";
 public static final String SINGLE_LINE="[^\\p{Cc}]*";
}
