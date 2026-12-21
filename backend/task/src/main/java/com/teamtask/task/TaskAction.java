package com.teamtask.task;

public enum TaskAction {
    start,
    submit,
    accept,
    reject,
    reopen,
    close;

    public static TaskAction parse(String raw) {
        if (raw == null) {
            return null;
        }
        for (TaskAction action : values()) {
            if (action.name().equals(raw)) {
                return action;
            }
        }
        return null;
    }
}
