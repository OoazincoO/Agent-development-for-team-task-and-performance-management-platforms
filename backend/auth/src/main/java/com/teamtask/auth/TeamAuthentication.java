package com.teamtask.auth;

import com.teamtask.common.security.TeamPrincipal;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.Set;

public class TeamAuthentication extends AbstractAuthenticationToken {

    private final TeamPrincipal principal;
    private final long tokenTenantId;
    private final long tokenDeptId;
    private final String jti;
    private final Instant accessExpiresAt;
    private final String actor;
    private final String traceId;
    private final Set<String> scopes;

    public TeamAuthentication(
            TeamPrincipal principal,
            long tokenTenantId,
            long tokenDeptId,
            String jti,
            Instant accessExpiresAt) {
        this(principal, tokenTenantId, tokenDeptId, jti, accessExpiresAt, null, null, Set.of());
    }

    public TeamAuthentication(
            TeamPrincipal principal,
            long tokenTenantId,
            long tokenDeptId,
            String jti,
            Instant accessExpiresAt,
            String actor,
            String traceId,
            Set<String> scopes) {
        super(principal.permissions().stream().map(SimpleGrantedAuthority::new).toList());
        this.principal = principal;
        this.tokenTenantId = tokenTenantId;
        this.tokenDeptId = tokenDeptId;
        this.jti = jti;
        this.accessExpiresAt = accessExpiresAt;
        this.actor = actor;
        this.traceId = traceId;
        this.scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return principal;
    }

    public long tokenTenantId() {
        return tokenTenantId;
    }

    public long tokenDeptId() {
        return tokenDeptId;
    }

    public String jti() {
        return jti;
    }

    public Instant accessExpiresAt() {
        return accessExpiresAt;
    }

    public String actor() {
        return actor;
    }

    public String traceId() {
        return traceId;
    }

    public Set<String> scopes() {
        return scopes;
    }

    public boolean delegated() {
        return actor != null && !actor.isBlank();
    }
}
