package com.restaurantos.modules.realtime.security;

import com.restaurantos.modules.auth.JwtService;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.repository.TenantAccessDao;
import com.restaurantos.modules.orders.repository.OrderQueryDao;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RealtimeChannelInterceptorTest {
    private JwtService jwt;
    private AuthDao auth;
    private PlatformAdminAccessDao admins;
    private TenantAccessDao access;
    private TenantFeatureAccess features;
    private RealtimeChannelInterceptor interceptor;
    private OrderQueryDao orders;
    private ServiceRequestDao serviceRequests;
    private final UUID user = UUID.randomUUID();
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private static final String SESSION_ID = "staff-session";
    private final UUID tokenId = UUID.randomUUID();

    @BeforeEach
    void setup() {
        jwt = mock(JwtService.class);
        auth = mock(AuthDao.class);
        admins = mock(PlatformAdminAccessDao.class);
        when(admins.active(user)).thenReturn(true);
        access = mock(TenantAccessDao.class);
        features = mock(TenantFeatureAccess.class);
        orders = mock(OrderQueryDao.class);
        serviceRequests = mock(ServiceRequestDao.class);
        interceptor = new RealtimeChannelInterceptor(jwt, auth, admins, access, features, orders, serviceRequests,mock(com.restaurantos.modules.dining.service.DiningSessionService.class), mock(com.restaurantos.modules.auth.PlatformAdminMfa.class));
    }

    private org.springframework.messaging.Message<byte[]> message(StompHeaderAccessor headers) {
        if (headers.getCommand() == StompCommand.SUBSCRIBE && headers.getSessionAttributes() == null) {
            headers.setSessionAttributes(new java.util.HashMap<>(java.util.Map.of(
                    "jwtExpiresAt", System.currentTimeMillis() + 60000L, "jwtIssuedAt", java.time.Instant.now(), "workspaceSessionId", tokenId)));
        }
        headers.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    @Test
    void rejectsUnauthenticatedConnection() {
        assertThrows(SecurityException.class, () -> interceptor.preSend(
            message(StompHeaderAccessor.create(StompCommand.CONNECT)), null));
    }

    @Test
    void rejectsClientPublishing() {
        assertThrows(SecurityException.class, () -> interceptor.preSend(
            message(StompHeaderAccessor.create(StompCommand.SEND)), null));
    }

    @Test
    void scopedSocketCannotSubscribeOutsideItsWorkspaceEvenWithPermission() {
        UUID source = UUID.randomUUID();
        var scope = new com.restaurantos.modules.auth.WorkspaceScope(tenant, false, source);
        var headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setSessionAttributes(new java.util.HashMap<>(java.util.Map.of(
                "jwtExpiresAt", System.currentTimeMillis() + 60000L, "jwtIssuedAt", java.time.Instant.now(),
                "workspaceSessionId", tokenId, "workspaceScope", scope)));
        UUID other = UUID.randomUUID();
        when(access.activeBranchExists(other, branch)).thenReturn(true);
        when(access.hasPermission(user, other, branch, "orders:read")).thenReturn(true);
        when(features.enabled(other, "GUEST_ORDERING")).thenReturn(true);
        headers.setDestination("/topic/tenants/" + other + "/branches/" + branch + "/orders");
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
        when(auth.activeWorkspaceMembership(user, tenant)).thenReturn(true);
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        assertNotNull(interceptor.preSend(message(headers), null));
        when(auth.revokedSession(source)).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsUnapprovedTopics() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/platform/admin");
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsCrossTenantSubscriptions() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void allowsAuthorizedOrderSubscription() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        assertNotNull(interceptor.preSend(message(headers), null));
    }
    @Test
    void allowsAuthorizedServiceRequestSubscription() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/service-requests");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "SERVICE_REQUESTS")).thenReturn(true);
        when(serviceRequests.tableService(tenant)).thenReturn(true);
        assertNotNull(interceptor.preSend(message(headers), null));
        when(serviceRequests.tableService(tenant)).thenReturn(false);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsServiceRequestSubscriptionWithoutEntitlement() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/service-requests");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsServiceRequestSubscriptionForOtherTenant() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/service-requests");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(features.enabled(tenant, "SERVICE_REQUESTS")).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsExpiredSessionEvenWithExistingPermission() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setSessionAttributes(new java.util.HashMap<>(java.util.Map.of("jwtExpiresAt", System.currentTimeMillis() - 1000L)));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsRevokedStaffAccountOnNewSubscription() {
        when(admins.active(user)).thenReturn(false);
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    private void connectStaff(long expiry) {
        interceptor.preSend(staffConnection(expiry), null);
    }

    private org.springframework.messaging.Message<byte[]> staffConnection(long expiry) {
        if (expiry <= System.currentTimeMillis()) {
            throw new IllegalArgumentException("Test connection must start with a valid token");
        }
        Claims claims = mock(Claims.class);
        when(claims.getSubject()).thenReturn(user.toString());
        when(claims.getExpiration()).thenReturn(new java.util.Date(expiry));
        when(claims.getId()).thenReturn(tokenId.toString());
        when(jwt.parse("staff-token")).thenReturn(claims);
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.CONNECT);
        headers.setSessionId(SESSION_ID);
        headers.setSessionAttributes(new java.util.HashMap<>());
        headers.setNativeHeader("Authorization", "Bearer staff-token");
        return message(headers);
    }

    private org.springframework.messaging.Message<byte[]> outboundOrderEvent() {
        var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setSessionId(SESSION_ID);
        headers.setSubscriptionId("sub-1");
        headers.setDestination("/topic/tenants/" + tenant + "/branches/" + branch + "/orders");
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    @Test
    void dropsOutboundEventAfterAccountRevocation() {
        connectStaff(System.currentTimeMillis() + 60000);
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        assertNotNull(interceptor.authorizeOutbound(outboundOrderEvent()));
        when(admins.active(user)).thenReturn(false);
        assertNull(interceptor.authorizeOutbound(outboundOrderEvent()));
    }

    @Test
    void dropsOutboundEventAfterPermissionRevocation() {
        connectStaff(System.currentTimeMillis() + 60000);
        when(access.activeBranchExists(tenant, branch)).thenReturn(true);
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
        when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
        assertNotNull(interceptor.authorizeOutbound(outboundOrderEvent()));
        when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(false);
        assertNull(interceptor.authorizeOutbound(outboundOrderEvent()));
    }

    @Test
    void dropsOutboundEventAfterDisconnect() {
        connectStaff(System.currentTimeMillis() + 60000);
        interceptor.disconnected(new org.springframework.web.socket.messaging.SessionDisconnectEvent(
                this, outboundOrderEvent(), SESSION_ID, org.springframework.web.socket.CloseStatus.NORMAL));
        assertNull(interceptor.authorizeOutbound(outboundOrderEvent()));
    }

    @Test
    void realBrokerUsesRecipientSessionForDeliveryAndRevocation() {
        var inbound = new ExecutorSubscribableChannel();
        var outbound = new ExecutorSubscribableChannel();
        var publications = new ExecutorSubscribableChannel();
        inbound.addInterceptor(interceptor);
        outbound.addInterceptor(new ChannelInterceptor() {
            @Override
            public org.springframework.messaging.Message<?> preSend(
                    org.springframework.messaging.Message<?> message, org.springframework.messaging.MessageChannel channel) {
                return interceptor.authorizeOutbound(message);
            }
        });
        var deliveries = new java.util.ArrayList<org.springframework.messaging.Message<?>>();
        outbound.subscribe(message -> {
            if (SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) == SimpMessageType.MESSAGE) {
                deliveries.add(message);
            }
        });
        var broker = new SimpleBrokerMessageHandler(inbound, outbound, publications, List.of("/topic/"));
        broker.start();
        try {
            when(access.activeBranchExists(tenant, branch)).thenReturn(true);
            when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(true);
            when(features.enabled(tenant, "GUEST_ORDERING")).thenReturn(true);
            inbound.send(staffConnection(System.currentTimeMillis() + 60000));
            String topic = "/topic/tenants/" + tenant + "/branches/" + branch + "/orders";
            StompHeaderAccessor subscription = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            subscription.setSessionId(SESSION_ID);
            subscription.setSubscriptionId("sub-1");
            subscription.setDestination(topic);
            subscription.setUser(new UsernamePasswordAuthenticationToken(user, null, List.of()));
            inbound.send(message(subscription));
            var publisher = new SimpMessagingTemplate(publications);
            publisher.convertAndSend(topic, "order event");
            assertEquals(1, deliveries.size());

            when(access.hasPermission(user, tenant, branch, "orders:read")).thenReturn(false);
            publisher.convertAndSend(topic, "order event");
            assertEquals(1, deliveries.size());
        } finally {
            broker.stop();
        }
    }

    @Test
    void rejectsGuestSubscriptionWithoutQrProof() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setDestination("/topic/guest/orders/" + UUID.randomUUID());
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

    @Test
    void rejectsGuestSubscriptionToOrderNotOnQrTable() {
        UUID order = UUID.randomUUID();
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setSessionAttributes(new java.util.HashMap<>(java.util.Map.of("guestQr", "other-table-qr")));
        headers.setDestination("/topic/guest/orders/" + order);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
        verify(orders).publicStatus("other-table-qr", order);
    }

    @Test
    void rejectsGuestConnectionWithoutCredentials() {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.CONNECT);
        assertThrows(SecurityException.class, () -> interceptor.preSend(message(headers), null));
    }

}
