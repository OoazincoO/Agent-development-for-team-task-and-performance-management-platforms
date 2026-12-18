package com.teamtask.llmgw.credential;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 默认审计实现：一条结构化日志，含事件类型、结果、已认证操作者、凭证 ID、请求 ID、Key 末 4 位和时间。
 * 不写明文、密文或指纹。末四位为空时记空值，不因此抛异常。
 * <p>
 * 在 #7 的真实认证接入之前，这里的操作者来自未签名的 {@code dev:} 令牌，不可信。
 * #7 合入并创建 audit.audit_log 之后，改为调用 audit.append_audit_log。
 */
@Component
public class LoggingCredentialAuditSink implements CredentialAuditSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingCredentialAuditSink.class);

    @Override
    public void append(CredentialAuditEvent event) {
        log.info("credential_audit action={} result={} actor_user_id={} credential_id={} request_id={} key_last4={} at={}",
                event.action(), event.result(), event.actorUserId(), event.credentialId(), event.requestId(),
                event.keyLast4(), Instant.now());
    }
}