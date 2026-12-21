package com.teamtask.common.security;

public final class Permissions {

    public static final String USER_READ = "user:read";
    public static final String USER_DISABLE = "user:disable";
    public static final String DEPT_READ = "dept:read";
    public static final String DEPT_WRITE = "dept:write";
    public static final String TASK_READ = "task:read";
    public static final String TASK_WRITE = "task:write";
    public static final String TASK_ACCEPT = "task:accept";
    public static final String TASK_CLOSE = "task:close";
    public static final String TASK_DUE_APPROVE = "task:due-approve";
    public static final String REPORT_READ = "report:read";
    public static final String REPORT_WRITE = "report:write";
    public static final String REPORT_REVIEW = "report:review";

    private Permissions() {
    }
}
