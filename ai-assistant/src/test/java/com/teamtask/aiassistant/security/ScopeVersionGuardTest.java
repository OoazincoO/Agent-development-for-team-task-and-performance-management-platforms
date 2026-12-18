package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.audit.RecordingAuditSink;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.ScopeDirectory.AccountScope;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScopeVersionGuardTest {

    @Test
    void missingStoreFailsClosedOutsideLocalAndIsAudited() {
        RecordingAuditSink audit = new RecordingAuditSink();
        ScopeVersionGuard guard = new ScopeVersionGuard(unavailable(), audit, new ObjectMapper());
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "", "SELF", Set.of(7L));
        AiException ex = assertThrows(AiException.class, () -> guard.enforce(user, "req-closed", false));
        assertEquals("UNAUTHORIZED", ex.code().name());
        assertEquals("req-closed", audit.events().get(0).requestId());
        assertTrue(audit.events().get(0).detailJson().contains("SCOPE_STORE_UNAVAILABLE"));
        assertTrue(ex.body("abc").containsKey("traceId"));
    }

    @Test
    void missingStoreIsSkippedInLocal() {
        RecordingAuditSink audit = new RecordingAuditSink();
        ScopeVersionGuard guard = new ScopeVersionGuard(unavailable(), audit, new ObjectMapper());
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "", "SELF", Set.of(7L));
        assertEquals(user, guard.enforce(user, "req-local", true));
        assertTrue(audit.events().isEmpty());
    }

    private static ScopeDirectory unavailable() {
        return new ScopeDirectory() {
            @Override
            public boolean userReadable() {
                return false;
            }

            @Override
            public boolean closureReadable() {
                return false;
            }

            @Override
            public Optional<AccountScope> load(long tenantId, long userId) {
                return Optional.empty();
            }

            @Override
            public Optional<Long> deptIdOf(long tenantId, long userId) {
                return Optional.empty();
            }

            @Override
            public List<Long> descendantDeptIds(long tenantId, long ancestorId) {
                return List.of();
            }
        };
    }
}
