package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.audit.AuditEvent;
import com.teamtask.aiassistant.audit.AuditSink;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.ScopeDirectory.AccountScope;
import com.teamtask.aiassistant.support.Ids;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class ScopeVersionGuard {

    private final ScopeDirectory directory;
    private final AuditSink audit;
    private final ObjectMapper mapper;

    public ScopeVersionGuard(ScopeDirectory directory, AuditSink audit, ObjectMapper mapper) {
        this.directory = directory;
        this.audit = audit;
        this.mapper = mapper;
    }

    public UserPrincipal enforce(UserPrincipal user, String requestId, boolean localOrTest) {
        if (!directory.userReadable()) {
            if (localOrTest) {
                return expandDepartments(user, requestId, localOrTest);
            }
            reject(user, requestId, "SCOPE_STORE_UNAVAILABLE");
        }
        Optional<AccountScope> account = directory.load(user.tenantId(), user.userId());
        if (account.isEmpty()) {
            reject(user, requestId, "UNKNOWN_USER");
        }
        AccountScope row = account.orElseThrow();
        if (row.status() != 1) {
            reject(user, requestId, "DISABLED");
        }
        if (row.scopeVer() != user.scopeVer()) {
            reject(user, requestId, "STALE_SCOPE");
        }
        if (row.deptId() != user.deptId()) {
            reject(user, requestId, "DEPT_CHANGED");
        }
        return expandDepartments(user, requestId, localOrTest);
    }

    private UserPrincipal expandDepartments(UserPrincipal user, String requestId, boolean localOrTest) {
        if (!"DEPT_AND_SUB".equals(user.dataScope())) {
            return user;
        }
        if (!directory.closureReadable()) {
            if (localOrTest) {
                return user;
            }
            reject(user, requestId, "SCOPE_STORE_UNAVAILABLE");
        }
        List<Long> descendants = directory.descendantDeptIds(user.tenantId(), user.deptId());
        return user.withVisibleDepts(new LinkedHashSet<>(descendants));
    }

    private void reject(UserPrincipal user, String requestId, String reason) {
        ObjectNode detail = mapper.createObjectNode();
        detail.put("reason", reason);
        detail.put("scope_ver", user.scopeVer());
        audit.append(new AuditEvent(
                user.tenantId(),
                Ids.snowflake(),
                "ai.auth.rejected",
                "DENIED",
                user.userId(),
                Long.toString(user.userId()),
                requestId,
                requestId,
                user.userId(),
                user.dataScope(),
                detail.toString()));
        throw new AiException(AiErrorCode.UNAUTHORIZED, "登录已失效");
    }
}
