package com.teamtask.llmgw.credential;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.teamtask.llmgw.config.RuntimeSettings;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CredentialAuditLogTest {

    @Test
    void revokeWithNullLast4IsAuditedWithoutTheKey() {
        ModelCredential row = new ModelCredential(
                3L, null, "https://api.deepseek.com", null, null, null,
                "local", null, "ACTIVE", Instant.EPOCH, 42L, Instant.EPOCH);
        ModelCredentialRepository repository = new ModelCredentialRepository() {
            @Override
            public ModelCredential upsertActive(Long tenantId, String baseUrl, com.teamtask.llmgw.crypto.EncryptedSecret secret, long updatedBy) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<ModelCredential> findActive(long tenantId) {
                return Optional.empty();
            }

            @Override
            public Optional<ModelCredential> findPlatformDefault() {
                return Optional.of(row);
            }

            @Override
            public void markStatus(long id, String status) {
            }

            @Override
            public void revoke(long id) {
            }
        };
        RuntimeSettings settings = mock(RuntimeSettings.class);
        when(settings.bump(anyString(), anyLong())).thenReturn(2);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> transactions = mock(ObjectProvider.class);
        Logger auditLog = (Logger) LoggerFactory.getLogger(LoggingCredentialAuditSink.class);
        auditLog.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
            CredentialService service = new CredentialService(
                    repository, null, null, null, settings, null, new UpstreamHealth(), transactions,
                    new LoggingCredentialAuditSink());
            assertThat(service.revokePlatform(42L, 1L)).containsEntry("status", "REVOKED");
        } finally {
            auditLog.detachAppender(appender);
        }
        assertThat(appender.list).singleElement().satisfies(event -> {
            String line = event.getFormattedMessage();
            assertThat(line).contains("action=MODEL_KEY_REVOKED")
                    .contains("result=SUCCESS")
                    .contains("actor_user_id=42")
                    .contains("credential_id=3")
                    .contains("request_id=null")
                    .contains("key_last4=null")
                    .contains("at=");
            assertThat(line).doesNotContain("sk-").doesNotContain("ciphertext").doesNotContain("fingerprint");
        });
    }

    @Test
    void requestIdUsesTraceIdWhenNoExplicitRequestIdIsSupplied() {
        String trace = "4bf92f3577b34da6a3ce929d0e0e4736";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("traceparent", "00-" + trace + "-00f067aa0ba902b7-01");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        MDC.clear();
        Logger auditLog = (Logger) LoggerFactory.getLogger(LoggingCredentialAuditSink.class);
        auditLog.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
            new LoggingCredentialAuditSink().append(new CredentialAuditEvent(
                    CredentialAuditEvent.REVOKED, "SUCCESS", 42L, 1L, "abcd", 3L, null, null));
        } finally {
            auditLog.detachAppender(appender);
            RequestContextHolder.resetRequestAttributes();
            MDC.clear();
        }
        assertThat(appender.list).singleElement().satisfies(event -> {
            String line = event.getFormattedMessage();
            assertThat(line).contains("request_id=" + trace).contains("key_last4=abcd");
            assertThat(line).doesNotContain("sk-").doesNotContain("ciphertext").doesNotContain("fingerprint");
        });
    }

    @Test
    void requestIdUsesMdcTraceWhenTheRequestHasNoTraceparent() {
        String trace = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        MDC.put("traceId", trace);
        Logger auditLog = (Logger) LoggerFactory.getLogger(LoggingCredentialAuditSink.class);
        auditLog.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
            new LoggingCredentialAuditSink().append(new CredentialAuditEvent(
                    CredentialAuditEvent.REVOKED, "SUCCESS", 42L, 1L, "abcd", 3L, null, "  "));
        } finally {
            auditLog.detachAppender(appender);
            MDC.clear();
        }
        assertThat(appender.list).singleElement().satisfies(event ->
                assertThat(event.getFormattedMessage()).contains("request_id=" + trace).contains("key_last4=abcd"));
    }

    @Test
    void explicitRequestIdWinsOverTheTraceInLoggingContext() {
        MDC.put("traceId", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        Logger auditLog = (Logger) LoggerFactory.getLogger(LoggingCredentialAuditSink.class);
        auditLog.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
            new LoggingCredentialAuditSink().append(new CredentialAuditEvent(
                    CredentialAuditEvent.CREATED, "SUCCESS", 42L, 1L, "wxyz", 8L, null, "req-explicit"));
        } finally {
            auditLog.detachAppender(appender);
            MDC.clear();
        }
        assertThat(appender.list).singleElement().satisfies(event ->
                assertThat(event.getFormattedMessage()).contains("request_id=req-explicit").contains("key_last4=wxyz"));
    }

    @Test
    void blankLast4IsStoredAsNullAndAFullKeyIsRejected() {
        CredentialAuditEvent blank = new CredentialAuditEvent(
                CredentialAuditEvent.REVOKED, "SUCCESS", 1L, 1L, "   ", 9L, null, "req-1");
        assertThat(blank.keyLast4()).isNull();
        assertThatThrownBy(() -> new CredentialAuditEvent(
                CredentialAuditEvent.REVOKED, "SUCCESS", 1L, 1L, "sk-not-just-four", 9L, null, "req-1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
