package com.restaurantos.modules.growth.repository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
@Repository public class GuestOffersDao{
 private final JdbcTemplate jdbc;public GuestOffersDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 private static final String FIELDS="""
 SELECT title,code,description,discount_type AS "discountType",discount_value AS "discountValue",minimum_order_amount AS "minimumOrderAmount",
 max_discount AS "maxDiscount",customer_eligibility AS "customerEligibility",per_customer_limit AS "perCustomerLimit",minimum_prior_visits AS "minimumPriorVisits",ends_at AS "endsAt"
 """ + PromotionAvailability.FROM;
 public List<Map<String,Object>> list(UUID tenant,UUID branch){return jdbc.queryForList(FIELDS+" AND public_offer ORDER BY ends_at,code LIMIT 30",branch,tenant);}
 public Optional<Map<String,Object>> check(UUID tenant,UUID branch,String code){return jdbc.queryForList(FIELDS+" AND code=? LIMIT 1",branch,tenant,code).stream().findFirst();}
}
