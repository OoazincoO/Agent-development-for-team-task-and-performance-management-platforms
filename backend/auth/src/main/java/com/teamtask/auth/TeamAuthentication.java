package com.teamtask.auth;

import com.teamtask.common.security.TeamPrincipal;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;

public class TeamAuthentication extends AbstractAuthenticationToken {

    private final TeamPrincipal principal;
    private final long tokenTenantId;
    private final long tokenDeptId;
    private final String jti;
    private final Instant accessExpiresAt;

    public TeamAuthentication(
            TeamPrincipal principal,
            long tokenTenantId,
            long tokenDeptId,
            String jti,
            Instant accessExpiresAt) {
        super(principal.permissions().stream().map(SimpleGrantedAuthority::new).toList());
        this.principal = principal;
        this.tokenTenantId = tokenTenantId;
        this.tokenDeptId = tokenDeptId;
        this.jti = jti;
        this.accessExpiresAt = accessExpiresAt;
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
}
