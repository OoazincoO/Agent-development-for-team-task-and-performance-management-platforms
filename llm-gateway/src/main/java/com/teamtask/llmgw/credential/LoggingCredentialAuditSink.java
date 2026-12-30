package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.web.CallerResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;

/**
 * 默认审计实现：一条结构化日志，含事件类型、结果、已认证操作者、凭证 ID、请求 ID、Key 末 4 位和时间。
 * 不写明文、密文或指纹。末四位为空时记空值，不因此抛异常。
 * <p>
 * 凭证接口还没有传入请求 ID。日志里的 request_id 在事件没有显式请求 ID 时，改用已经在场的 trace id：
 * 先看事件上的 traceId，再看 MDC 的 {@code traceId} / {@code trace_id}，最后看当前请求的 {@code traceparent}。
 * <p>
 * 在 #7 的真实认证接入之前，这里的操作者来自未签名的 {@code dev:} 令牌，不可信。
 * postgres 模式改由 {@link JdbcCredentialAuditSink} 写入 {@code audit.append_audit_log}。
 */
@Component
@Profile("!postgres")
public class LoggingCredentialAuditSink implements CredentialAuditSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingCredentialAuditSink.class);

    @Override
    public void append(CredentialAuditEvent event) {
        log.info("credential_audit action={} result={} actor_user_id={} credential_id={} request_id={} key_last4={} at={}",
                event.action(), event.result(), event.actorUserId(), event.credentialId(),
                correlatedRequestId(event), event.keyLast4(), Instant.now());
    }

    static String correlatedRequestId(CredentialAuditEvent event) {
        if (hasText(event.requestId())) {
            return event.requestId();
        }
        if (hasText(event.traceId())) {
            return event.traceId();
        }
        String fromMdc = firstText(MDC.get("traceId"), MDC.get("trace_id"));
        if (fromMdc != null) {
            return fromMdc;
        }
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            HttpServletRequest request = servlet.getRequest();
            return CallerResolver.traceId(request);
        }
        return null;
    }

    private static String firstText(String preferred, String fallback) {
        if (hasText(preferred)) {
            return preferred;
        }
        return hasText(fallback) ? fallback : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}