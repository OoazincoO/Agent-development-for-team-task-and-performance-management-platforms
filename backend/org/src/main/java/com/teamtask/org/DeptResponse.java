package com.teamtask.org;

public record DeptResponse(String id, String parentId, String name, int depth) {

    public static DeptResponse from(DeptRow row) {
        return new DeptResponse(
                Long.toString(row.id()),
                row.parentId() == null ? null : Long.toString(row.parentId()),
                row.name(),
                row.depth());
    }
}
