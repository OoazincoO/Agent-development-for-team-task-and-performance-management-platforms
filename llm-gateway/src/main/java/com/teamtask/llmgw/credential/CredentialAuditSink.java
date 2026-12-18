package com.teamtask.llmgw.credential;

/**
 * 凭证审计的唯一写入入口。
 * 当前实现只写结构化日志。#7 已经在 main 上创建了 {@code audit.audit_log}，
 * 但网关没有自己的数据库角色，也没有 {@code USAGE ON SCHEMA audit}
 * 或 {@code EXECUTE ON FUNCTION audit.append_audit_log}。这两项授权属于后端/安全迁移，这里不加。
 * detail 将来仍然只含 key_last4。
 */
public interface CredentialAuditSink {

    void append(CredentialAuditEvent event);
}