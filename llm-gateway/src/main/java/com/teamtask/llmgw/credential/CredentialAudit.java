package com.teamtask.llmgw.credential;

/**
 * 凭证审计的唯一写入入口。
 * postgres profile 的实现调用 backend V200 的 {@code audit.append_audit_log}
 * （先 {@code set_config('app.tenant_id', 操作者租户, true)}，detail 只有 key_last4）。
 * 不直接 INSERT audit.audit_log。
 */
public interface CredentialAudit {

    void append(CredentialAuditEvent event);
}