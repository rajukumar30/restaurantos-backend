package com.restaurantos.modules.analytics.service;
import com.restaurantos.modules.analytics.dto.OwnerAnalyticsDto.Report;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.core.Authentication;
public interface OwnerAnalyticsService{
 Report report(UUID tenant,UUID branch,Integer days,LocalDate from,LocalDate to,Authentication auth);
}
