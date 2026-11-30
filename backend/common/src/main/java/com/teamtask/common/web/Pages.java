package com.teamtask.common.web;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;

public final class Pages {

    public record Window(int page, int size, int offset) {
    }

    private Pages() {
    }

    public static Window of(int page, int size) {
        if (page < 1) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "page 从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "size 必须在 1 到 100 之间");
        }
        int offset;
        try {
            offset = Math.multiplyExact(page - 1, size);
        } catch (ArithmeticException ex) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "page 超出范围");
        }
        return new Window(page, size, offset);
    }
}
