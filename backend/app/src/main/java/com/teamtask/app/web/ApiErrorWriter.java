package com.teamtask.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.error.ErrorDetail;
import com.teamtask.common.error.ErrorResponse;
import com.teamtask.common.web.TraceIds;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

@Component
public class ApiErrorWriter {

    private final ObjectMapper objectMapper;

    public ApiErrorWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void write(HttpServletResponse response, int status, String code, String message, List<ErrorDetail> details)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        objectMapper.writeValue(response.getWriter(), new ErrorResponse(code, message, TraceIds.current(), details));
    }
}
