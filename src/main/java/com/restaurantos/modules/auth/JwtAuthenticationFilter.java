package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.*;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtService jwtService;
    private final PlatformAdminAccessDao adminAccess;
    private final AuthDao authDao;
    private final TenantFeatureAccess features;
    private final PlatformAdminMfa adminMfa;

    public JwtAuthenticationFilter(JwtService jwtService, PlatformAdminAccessDao adminAccess,AuthDao authDao,TenantFeatureAccess features,
                                   PlatformAdminMfa adminMfa) {
        this.jwtService = jwtService;
        this.adminAccess = adminAccess;
        this.authDao=authDao;
        this.features=features;
        this.adminMfa=adminMfa;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            try {
                Claims claims = jwtService.parse(header.substring(7));
                UUID userId = UUID.fromString(claims.getSubject());
                JwtService.Session session = JwtService.session(claims);
                WorkspaceScope scope = WorkspaceScope.from(claims);
                if (authDao.passwordReplacedSince(userId, JwtService.issuedAt(claims)) ||
                        authDao.revokedSession(session.id()) ||
                        (scope != null && authDao.revokedSession(scope.sourceSessionId()))) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Session revoked");
                    return;
                }
                String uri = request.getRequestURI();
                if (JwtService.identityOnly(claims) && (scope != null ||
                        !(uri.equals("/api/v1/auth/logout") || (JwtService.mobileIdentity(claims)
                            ? uri.equals("/api/v1/auth/mobile/select") : uri.equals("/api/v1/auth/workspace/issue"))))) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN, "Identity session cannot access workspace APIs");
                    return;
                }
                List<?> roles = claims.get("authorities", List.class);
                boolean platformSession = roles != null && roles.contains("PLATFORM_ADMIN");
                if (scope != null && (scope.platform() != platformSession || !scope.allowsPath(uri))) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN, "Workspace scope denied");
                    return;
                }
                if (platformSession && !adminMfa.authorizes(userId, claims.get("platformMfa", String.class))) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Platform administrator sign-in required");
                    return;
                }
                boolean active = platformSession ? adminAccess.active(userId) : authDao.activeUser(userId);
                if (!active) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN, "Account access revoked");
                    return;
                }
                if (scope != null && !scope.platform() &&
                        !authDao.activeWorkspaceMembership(userId, scope.tenantId())) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN, "Workspace membership revoked");
                    return;
                }
                var authorities = roles == null ? List.<SimpleGrantedAuthority>of() :
                    roles.stream().map(String::valueOf).map(SimpleGrantedAuthority::new).toList();
                // Recheck operational staff access on every tenant API call, including existing JWTs.
                java.util.regex.Matcher tenantPath=java.util.regex.Pattern
                    .compile("^/api/v1/tenants/([0-9a-fA-F-]{36})(?:/|$)").matcher(uri);
                if(tenantPath.find() && !operationalAccess(userId,UUID.fromString(tenantPath.group(1)))){
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "Account disabled or access denied. Contact your restaurant administrator.");
                    return;
                }
                var authentication = new UsernamePasswordAuthenticationToken(userId, null, authorities);
                authentication.setDetails(session);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (JwtException | IllegalArgumentException ignored) {
                SecurityContextHolder.clearContext();
                String uri = request.getRequestURI();
                if (uri.startsWith("/api/v1/") && !uri.startsWith("/api/v1/public/")
                        && !uri.equals("/api/v1/auth/login")) {
                    response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or expired session");
                    return;
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean operationalAccess(UUID userId,UUID tenantId){
        List<String> roles=authDao.roleKeys(userId,tenantId).stream()
            .map(r->r.toUpperCase(Locale.ROOT)).toList();
        if(roles.isEmpty())return true; // Normal tenant authorization still applies downstream.
        if(roles.stream().anyMatch(r->!r.equals("KITCHEN")&&!r.equals("KITCHEN_STAFF")
            &&!r.equals("WAITER")&&!r.equals("WAITER_STAFF")))return true;
        return (roles.stream().anyMatch(r->r.equals("KITCHEN")||r.equals("KITCHEN_STAFF"))
                &&features.enabled(tenantId,"KITCHEN_DISPLAY"))
            ||(roles.stream().anyMatch(r->r.equals("WAITER")||r.equals("WAITER_STAFF"))
                &&features.enabled(tenantId,"WAITER_DASHBOARD"));
    }
}
