package com.teamtask.common.error;

import java.util.List;

public record ErrorResponse(String code, String message, String traceId, List<ErrorDetail> details) {

    public ErrorResponse {
        details = details == null ? List.of() : List.copyOf(details);
    }
}
