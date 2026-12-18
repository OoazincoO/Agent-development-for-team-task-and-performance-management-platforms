package com.teamtask.org;

public record DeptRow(long id, long tenantId, Long parentId, String name, int depth, boolean deleted) {
}
