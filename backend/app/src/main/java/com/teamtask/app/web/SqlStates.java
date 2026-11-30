package com.teamtask.app.web;

import java.sql.SQLException;

public final class SqlStates {

    private SqlStates() {
    }

    public static String find(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return "";
    }
}
