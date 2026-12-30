package com.teamtask.llmgw.credential;

/**
 * 凭证审计的唯一写入入口。
 * postgres 模式下走 {@code audit.append_audit_log}，detail 只含 key_last4。
 * 无库启动时仍写结构化日志。
 */
public interface CredentialAuditSink {

    void append(CredentialAuditEvent event);
}
