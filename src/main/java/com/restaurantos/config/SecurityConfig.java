package com.restaurantos.config;

import com.restaurantos.modules.auth.JwtAuthenticationFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter,
                                            @Qualifier("corsConfigurationSource") CorsConfigurationSource corsSource) throws Exception {
        return http.cors(cors -> cors.configurationSource(corsSource))
                .headers(headers -> headers
                    .contentTypeOptions(options -> {})
                    .frameOptions(frame -> frame.deny())
                    .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                    .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000)))
                // Authentication uses explicit bearer and guest token headers. Revisit for cookie sessions.
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/ws/realtime", "/actuator/health", "/actuator/info", "/api/v1/health", "/api/v1/auth/login", "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset", "/api/v1/auth/mobile/login", "/api/v1/auth/mobile/refresh", "/api/v1/auth/mobile/revoke", "/api/v1/auth/workspace/exchange", "/api/v1/auth/workspace/login", "/api/v1/public/onboarding/plans", "/api/v1/public/onboarding/applications", "/api/v1/public/onboarding/register", "/api/v1/public/onboarding/invitation", "/api/v1/public/qr/**", "/api/v1/public/pickup/**", "/api/v1/public/receipts/**", "/api/v1/public/restaurants/**", "/api/v1/public/guest-website/images/**", "/api/v1/public/menu/images/**").permitAll()
                        .requestMatchers("/api/v1/platform/**").hasAuthority("PLATFORM_ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class).build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${restaurantos.cors.allowed-origins:https://restaurantos-frontend-git-5b3cfe-hypertextrjgmailcoms-projects.vercel.app}") String allowedOrigins,
            @Value("${restaurantos.tenant-base-domain:orvilo.byraju.in}") String tenantBaseDomain) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(TenantOrigins.exact(allowedOrigins, tenantBaseDomain));
        configuration.setAllowedOriginPatterns(TenantOrigins.patterns(tenantBaseDomain));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key", "X-Dining-Session", "X-Pickup-Token"));
        configuration.setExposedHeaders(List.of("Location"));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }
}
