package com.restaurantos.modules.realtime.security;

import com.restaurantos.modules.auth.JwtService;
import com.restaurantos.modules.auth.WorkspaceScope;
import com.restaurantos.modules.auth.PlatformAdminMfa;
import com.restaurantos.modules.dining.service.DiningSessionService;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.repository.TenantAccessDao;
import com.restaurantos.modules.orders.repository.OrderQueryDao;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import io.jsonwebtoken.JwtException;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import java.security.Principal;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class RealtimeChannelInterceptor implements ChannelInterceptor {
    private static final Pattern ORDER_TOPIC = Pattern.compile(
        "^/topic/tenants/([0-9a-fA-F-]{36})/branches/([0-9a-fA-F-]{36})/(orders|service-requests|billing|floor)$");
    private static final Pattern GUEST_ORDER_TOPIC = Pattern.compile("^/topic/guest/orders/([0-9a-fA-F-]{36})$");
    private static final Pattern GUEST_SERVICE_TOPIC = Pattern.compile("^/topic/guest/tables/([0-9a-fA-F-]{36})/(service-requests|bill)$");
    private static final Pattern GUEST_MENU_TOPIC = Pattern.compile("^/topic/guest/branches/([0-9a-fA-F-]{36})/menu$");
    private final ServiceRequestDao serviceRequests;
    private final DiningSessionService dining;
    private final OrderQueryDao orders;
    private final JwtService jwt;
    private final AuthDao auth;
    private final PlatformAdminAccessDao admins;
    private final TenantAccessDao access;
    private final TenantFeatureAccess features;
    private final PlatformAdminMfa adminMfa;
    private final Map<String, ConnectedSession> sessions = new ConcurrentHashMap<>();

    private record ConnectedSession(Principal principal, Map<String, Object> attributes) {}

    public RealtimeChannelInterceptor(JwtService jwt, AuthDao auth, PlatformAdminAccessDao admins,
                                      TenantAccessDao access, TenantFeatureAccess features, OrderQueryDao orders,
                                      ServiceRequestDao serviceRequests, DiningSessionService dining, PlatformAdminMfa adminMfa) {
        this.serviceRequests = serviceRequests;this.dining=dining;
        this.orders = orders;
        this.jwt = jwt;
        this.auth = auth;
        this.admins = admins;
        this.access = access;
        this.features = features;
        this.adminMfa = adminMfa;
    }

    /**
     * Revalidate every broker delivery for an existing subscription. Returning null drops
     * the message if a JWT expired, an account was revoked or permissions changed.
     * This does not close the socket; it prevents further delivery of protected events.
     */
    public Message<?> authorizeOutbound(Message<?> message) {
        SimpMessageHeaderAccessor outbound = SimpMessageHeaderAccessor.wrap(message);
        if (outbound.getMessageType() != SimpMessageType.MESSAGE)
            return message;
        String sessionId = outbound.getSessionId();
        ConnectedSession session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null || outbound.getSubscriptionId() == null)
            return null;
        StompHeaderAccessor check = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        check.setDestination(outbound.getDestination());
        check.setUser(session.principal());
        check.setSessionAttributes(session.attributes());
        check.setLeaveMutable(true);
        try {
            preSend(org.springframework.messaging.support.MessageBuilder.createMessage(
                    new byte[0], check.getMessageHeaders()), null);
            return message;
        } catch (SecurityException ex) {
            return null;
        }
    }

    @EventListener
    public void disconnected(SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (headers == null) return message;
        StompCommand command = headers.getCommand();
        if (command == null) return message;
        if (command == StompCommand.CONNECT) {
            String sessionId = headers.getSessionId();
            if (sessionId == null || headers.getSessionAttributes() == null)
                throw new SecurityException("Session unavailable");
            String bearer = headers.getFirstNativeHeader("Authorization");
            if (bearer == null || !bearer.startsWith("Bearer ")) {
                String guestQr = headers.getFirstNativeHeader("X-Guest-QR");
                if (guestQr == null || guestQr.isBlank() || guestQr.length() > 256)
                    throw new SecurityException("Authentication required");
                headers.getSessionAttributes().put("guestQr", guestQr);
                String proof = headers.getFirstNativeHeader("X-Dining-Session");
                Map<String, Object> guestAttributes = Map.of("guestQr", guestQr);
                if (proof != null && proof.length() == 64) {
                    headers.getSessionAttributes().put("diningSession", proof);
                    guestAttributes = Map.of("guestQr", guestQr, "diningSession", proof);
                }
                sessions.put(sessionId, new ConnectedSession(null, guestAttributes));
                return message;
            }
            try {
                var claims = jwt.parse(bearer.substring(7));
                if (JwtService.identityOnly(claims))
                    throw new SecurityException("Identity session cannot access realtime");
                UUID userId = UUID.fromString(claims.getSubject());
                JwtService.Session session = JwtService.session(claims);
                var authorities = claims.get("authorities", List.class);
                boolean privileged = authorities != null && authorities.contains("PLATFORM_ADMIN");
                String enrollmentId = claims.get("platformMfa", String.class);
                if (privileged && (!admins.active(userId) || !adminMfa.authorizes(userId, enrollmentId)))
                    throw new SecurityException("Platform administrator sign-in required");
                WorkspaceScope scope = WorkspaceScope.from(claims);
                if (scope != null && (scope.platform() || privileged ||
                        !auth.activeWorkspaceMembership(userId, scope.tenantId())))
                    throw new SecurityException("Workspace scope denied");
                Instant issuedAt = JwtService.issuedAt(claims);
                if (auth.passwordReplacedSince(userId, issuedAt) || auth.revokedSession(session.id()) ||
                        (scope != null && auth.revokedSession(scope.sourceSessionId())))
                    throw new SecurityException("Session revoked");
                if (!admins.active(userId) && auth.activeMemberships(userId).isEmpty())
                    throw new SecurityException("Account access revoked");
                Date expiration = claims.getExpiration();
                if (expiration == null || !expiration.toInstant().isAfter(Instant.now()))
                    throw new SecurityException("Expired credentials");
                long expiresAt = expiration.getTime();
                headers.getSessionAttributes().put("jwtExpiresAt", expiresAt);
                headers.getSessionAttributes().put("workspaceSessionId", session.id());
                headers.getSessionAttributes().put("jwtIssuedAt", issuedAt);
                if (privileged) headers.getSessionAttributes().put("platformMfa", enrollmentId);
                var principal = new UsernamePasswordAuthenticationToken(userId, null, List.of());
                headers.setUser(principal);
                Map<String, Object> sessionAttributes = privileged
                        ? Map.<String, Object>of("jwtExpiresAt", expiresAt, "jwtIssuedAt", issuedAt, "workspaceSessionId", session.id(), "platformMfa", enrollmentId)
                        : Map.<String, Object>of("jwtExpiresAt", expiresAt, "jwtIssuedAt", issuedAt, "workspaceSessionId", session.id());
                if (scope != null) {
                    headers.getSessionAttributes().put("workspaceScope", scope);
                    var scoped = new java.util.HashMap<>(sessionAttributes);
                    scoped.put("workspaceScope", scope);
                    sessionAttributes = Map.copyOf(scoped);
                }
                sessions.put(sessionId, new ConnectedSession(principal, sessionAttributes));
            } catch (JwtException | IllegalArgumentException e) {
                throw new SecurityException("Invalid or expired credentials");
            }
        } else if (command == StompCommand.SUBSCRIBE) {
            String destination = headers.getDestination();
            Matcher guest = GUEST_ORDER_TOPIC.matcher(destination == null ? "" : destination);
            if (guest.matches()) {
                Object qr = headers.getSessionAttributes() == null ? null : headers.getSessionAttributes().get("guestQr");
                if (!(qr instanceof String qrToken) || orders.publicStatus(qrToken, UUID.fromString(guest.group(1))).isEmpty())
                    throw new SecurityException("Guest order subscription denied");
                return message;
            }
            Matcher guestService = GUEST_SERVICE_TOPIC.matcher(destination == null ? "" : destination);
            if (guestService.matches()) {
                Object qr = headers.getSessionAttributes() == null ? null : headers.getSessionAttributes().get("guestQr");
                if (!(qr instanceof String qrToken)) throw new SecurityException("Guest table authentication required");
                Object session=headers.getSessionAttributes().get("diningSession");
                if(!(session instanceof String proof)||!dining.socketAllowed(qrToken,proof,UUID.fromString(guestService.group(1))))throw new SecurityException("Dining session required");
                var tables = serviceRequests.tables(qrToken);
                if (tables.isEmpty() || !tables.getFirst().id().equals(UUID.fromString(guestService.group(1)))
                        || !features.enabled(tables.getFirst().tenantId(), "bill".equals(guestService.group(2))?"GUEST_ORDERING":"SERVICE_REQUESTS"))
                    throw new SecurityException("Guest service subscription denied");
                return message;
            }
            Matcher guestMenu = GUEST_MENU_TOPIC.matcher(destination == null ? "" : destination);
            if (guestMenu.matches()) {
                Object qr = headers.getSessionAttributes() == null ? null : headers.getSessionAttributes().get("guestQr");
                if (!(qr instanceof String qrToken)) throw new SecurityException("Guest table authentication required");
                var tables = serviceRequests.tables(qrToken);
                if (tables.isEmpty() || !tables.getFirst().branchId().equals(UUID.fromString(guestMenu.group(1))))
                    throw new SecurityException("Guest menu subscription denied");
                return message;
            }
            Principal principal = headers.getUser();
            if (!(principal instanceof UsernamePasswordAuthenticationToken token)
                    || !(token.getPrincipal() instanceof UUID userId))
                throw new SecurityException("Authentication required");
            Object expiresAt = headers.getSessionAttributes() == null ? null : headers.getSessionAttributes().get("jwtExpiresAt");
            if (!(expiresAt instanceof Long expiry) || expiry <= System.currentTimeMillis())
                throw new SecurityException("Session expired; reconnect required");
            Object workspaceSession = headers.getSessionAttributes().get("workspaceSessionId");
            if (!(workspaceSession instanceof UUID id) || auth.revokedSession(id)
                    || !(headers.getSessionAttributes().get("jwtIssuedAt") instanceof Instant issuedAt)
                    || auth.passwordReplacedSince(userId, issuedAt))
                throw new SecurityException("Session revoked");
            if (headers.getSessionAttributes().get("platformMfa") instanceof String enrollment
                    && (!admins.active(userId) || !adminMfa.authorizes(userId, enrollment)))
                throw new SecurityException("Platform administrator sign-in required");
            // Recheck account revocation for each new subscription, not only at CONNECT.
            if (!admins.active(userId) && auth.activeMemberships(userId).isEmpty())
                throw new SecurityException("Account access revoked");
            Matcher match = ORDER_TOPIC.matcher(destination == null ? "" : destination);
            if (!match.matches()) throw new SecurityException("Subscription not allowed");
            UUID tenantId = UUID.fromString(match.group(1));
            if (headers.getSessionAttributes().get("workspaceScope") instanceof WorkspaceScope scope &&
                    (!scope.allowsTenant(tenantId) || auth.revokedSession(scope.sourceSessionId())
                        || !auth.activeWorkspaceMembership(userId, tenantId)))
                throw new SecurityException("Workspace scope denied");
            UUID branchId = UUID.fromString(match.group(2));
            String topic = match.group(3);
            if ("floor".equals(topic)) {
                if(!access.activeBranchExists(tenantId,branchId)||!access.hasPermission(userId,tenantId,branchId,"floor:read")||!features.enabled(tenantId,"GUEST_ORDERING"))throw new SecurityException("Floor access denied");
                return message;
            }
            if (!access.activeBranchExists(tenantId, branchId)
                    || !access.hasPermission(userId, tenantId, branchId, "billing".equals(topic) ? "payments:read" : "orders:read")
                    || (!"billing".equals(topic) && !features.enabled(tenantId, "service-requests".equals(topic) ? "SERVICE_REQUESTS" : "GUEST_ORDERING"))
                    || ("service-requests".equals(topic) && !serviceRequests.tableService(tenantId)))
                throw new SecurityException("Subscription access denied");
        } else if (command == StompCommand.SEND) {
            // Clients never publish events directly; business mutations use authenticated REST.
            throw new SecurityException("Client publishing is disabled");
        }
        return message;
    }
}
