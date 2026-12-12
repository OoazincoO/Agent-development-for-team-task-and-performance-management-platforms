package com.teamtask.llmgw.credential;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 默认审计实现：一条结构化日志，只含事件类型、已认证操作者、Key 末 4 位和时间。
 * 不写明文、密文或指纹。
 * #7 合入并创建 audit.audit_log 之后，改为调用 audit.append_audit_log。
 */
@Component
public class LoggingCredentialAuditSink implements CredentialAuditSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingCredentialAuditSink.class);

    @Override
    public void append(CredentialAuditEvent event) {
        log.info("credential_audit action={} actor_user_id={} key_last4={} at={}",
                event.action(), event.actorUserId(), event.keyLast4(), Instant.now());
    }
}