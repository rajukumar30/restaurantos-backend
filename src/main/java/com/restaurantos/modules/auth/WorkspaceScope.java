package com.restaurantos.modules.auth;

import io.jsonwebtoken.Claims;
import java.util.UUID;
import java.util.regex.Pattern;

/** Signed workspace boundary. Legacy tokens have no scope and retain their existing behavior. */
public record WorkspaceScope(UUID tenantId, boolean platform, UUID sourceSessionId) {
    private static final Pattern TENANT_PATH = Pattern.compile("^/api/v1/tenants/([0-9a-fA-F-]{36})(?:/.*)?$");

    public WorkspaceScope {
        if ((tenantId == null) == !platform || sourceSessionId == null)
            throw new IllegalArgumentException("Invalid workspace scope");
    }

    public static WorkspaceScope from(Claims claims) {
        String kind = claims.get("workspaceKind", String.class);
        String tenant = claims.get("workspaceTenant", String.class);
        String source = claims.get("workspaceSource", String.class);
        if (kind == null && tenant == null && source == null) return null;
        if (source == null) throw new IllegalArgumentException("Missing workspace source");
        UUID sourceId = UUID.fromString(source);
        if ("PLATFORM".equals(kind) && tenant == null) return new WorkspaceScope(null, true, sourceId);
        if ("TENANT".equals(kind) && tenant != null) return new WorkspaceScope(UUID.fromString(tenant), false, sourceId);
        throw new IllegalArgumentException("Invalid workspace scope");
    }

    public boolean allowsPath(String path) {
        if ("/api/v1/auth/logout".equals(path) || "/api/v1/auth/password/change".equals(path)) return true;
        if (platform) return path.equals("/api/v1/platform") || path.startsWith("/api/v1/platform/");
        var match = TENANT_PATH.matcher(path);
        return match.matches() && tenantId.equals(UUID.fromString(match.group(1)));
    }

    public boolean allowsTenant(UUID tenant) {
        return !platform && tenantId.equals(tenant);
    }
}
