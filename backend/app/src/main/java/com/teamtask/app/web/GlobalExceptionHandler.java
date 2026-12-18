package com.teamtask.app.web;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.error.ErrorDetail;
import com.teamtask.common.error.ErrorResponse;
import com.teamtask.common.web.TraceIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final SecurityMetrics metrics;

    public GlobalExceptionHandler(SecurityMetrics metrics) {
        this.metrics = metrics;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> api(ApiException ex) {
        if (ex.status() >= 500) {
            log.error("api error {}", ex.code(), ex);
        }
        return ResponseEntity.status(ex.status()).body(body(ex.code(), ex.getMessage(), ex.details()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> validation(MethodArgumentNotValidException ex) {
        List<ErrorDetail> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> new ErrorDetail(error.getField(), error.getDefaultMessage()))
                .toList();
        return ResponseEntity.badRequest().body(body(ErrorCode.VALIDATION_ERROR, "请求参数不合法", details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorResponse> malformed(Exception ex) {
        return ResponseEntity.badRequest().body(body(ErrorCode.VALIDATION_ERROR, "请求参数不合法", List.of()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> missing(NoResourceFoundException ex) {
        return ResponseEntity.status(404).body(body(ErrorCode.NOT_FOUND, "资源不存在", List.of()));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ErrorResponse> data(DataAccessException ex) {
        if (isMissingTenantContext(SqlStates.find(ex))) {
            metrics.missingTenant();
            log.error("tenant context missing");
            return ResponseEntity.internalServerError()
                    .body(body(ErrorCode.TENANT_CONTEXT_MISSING, "缺少租户上下文", List.of()));
        }
        log.error("data access failed", ex);
        return ResponseEntity.internalServerError().body(body(ErrorCode.INTERNAL, "服务器内部错误", List.of()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> fallback(Exception ex) {
        log.error("unhandled error", ex);
        return ResponseEntity.internalServerError().body(body(ErrorCode.INTERNAL, "服务器内部错误", List.of()));
    }

    static boolean isMissingTenantContext(String sqlState) {
        return "42704".equals(sqlState) || "22P02".equals(sqlState);
    }

    private static ErrorResponse body(String code, String message, List<ErrorDetail> details) {
        return new ErrorResponse(code, message, TraceIds.current(), details);
    }
}
