package com.teamtask.llmgw.credential;

/**
 * 凭证审计的唯一写入入口。
 * 当前默认实现只写结构化日志。
 * audit.audit_log 由尚未合入的 #7 创建，所以现在不能调用 audit.append_audit_log，也不为此加授权迁移。
 * #7 合入后，把这里的实现换成调用 audit.append_audit_log，detail 仍只含 key_last4。
 */
public interface CredentialAuditSink {

    void append(CredentialAuditEvent event);
}