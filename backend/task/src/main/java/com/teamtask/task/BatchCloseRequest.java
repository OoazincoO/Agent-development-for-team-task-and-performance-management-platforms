package com.teamtask.task;

import com.fasterxml.jackson.annotation.JsonAlias;

import java.util.List;

public record BatchCloseRequest(
        List<Long> ids,
        @JsonAlias("closeReason") String close_reason,
        String aiTraceId
) {
}
