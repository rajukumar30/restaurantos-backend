package com.restaurantos.modules.realtime.config;

import com.restaurantos.modules.realtime.security.RealtimeChannelInterceptor;
import com.restaurantos.config.TenantOrigins;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class RealtimeWebSocketConfig implements WebSocketMessageBrokerConfigurer {
    private final RealtimeChannelInterceptor security;
    private final String[] origins;
    private final String[] originPatterns;

    public RealtimeWebSocketConfig(RealtimeChannelInterceptor security,
            @Value("${restaurantos.cors.allowed-origins:https://restaurantos-frontend-git-5b3cfe-hypertextrjgmailcoms-projects.vercel.app}") String allowedOrigins,
            @Value("${restaurantos.tenant-base-domain:orvilo.byraju.in}") String tenantBaseDomain) {
        this.security = security;
        this.origins = TenantOrigins.exact(allowedOrigins, tenantBaseDomain).toArray(String[]::new);
        this.originPatterns = TenantOrigins.patterns(tenantBaseDomain).toArray(String[]::new);
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws/realtime").setAllowedOrigins(origins).setAllowedOriginPatterns(originPatterns);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic/");
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(new org.springframework.messaging.support.ChannelInterceptor() {
            @Override
            public org.springframework.messaging.Message<?> preSend(
                    org.springframework.messaging.Message<?> message,
                    org.springframework.messaging.MessageChannel channel) {
                return security.authorizeOutbound(message);
            }
        });
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(security);
    }
}
