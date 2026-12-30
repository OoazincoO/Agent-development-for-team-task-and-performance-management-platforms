package com.teamtask.stats;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

final class StatsWindows {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private StatsWindows() {
    }

    record Window(LocalDate from, LocalDate to) {
        Instant startInclusive() {
            return from.atStartOfDay(ZONE).toInstant();
        }

        Instant endExclusive() {
            return to.plusDays(1).atStartOfDay(ZONE).toInstant();
        }

        boolean contains(LocalDate date) {
            return date != null && !date.isBefore(from) && !date.isAfter(to);
        }

        boolean contains(Instant instant) {
            return instant != null && !instant.isBefore(startInclusive()) && instant.isBefore(endExclusive());
        }
    }

    static Window resolve(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(ZONE);
        if (from == null && to == null) {
            LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            return new Window(monday, monday.plusDays(6));
        }
        if (from == null || to == null) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "from 与 to 必须同时提供");
        }
        if (to.isBefore(from)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "结束日期不能早于开始日期");
        }
        if (from.plusDays(366).isBefore(to)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "统计区间不能超过 366 天");
        }
        return new Window(from, to);
    }

    static String dueBasis(String raw) {
        if (raw == null || raw.isBlank() || "BASELINE".equalsIgnoreCase(raw) || "baseline".equals(raw)) {
            return "BASELINE";
        }
        if ("CURRENT".equalsIgnoreCase(raw) || "current".equals(raw)) {
            return "CURRENT";
        }
        throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "dueBasis 只支持 BASELINE 或 CURRENT");
    }

    static String grain(String raw, boolean ai) {
        if (raw == null || raw.isBlank()) {
            return ai ? "DAY" : "WEEK";
        }
        String value = raw.trim().toUpperCase();
        if (ai && ("DAY".equals(value) || "WEEK".equals(value))) {
            return value;
        }
        if (!ai && ("WEEK".equals(value) || "MONTH".equals(value))) {
            return value;
        }
        throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, ai
                ? "grain 只支持 DAY 或 WEEK"
                : "grain 只支持 WEEK 或 MONTH");
    }

    static List<Window> buckets(Window range, String grain) {
        List<Window> buckets = new ArrayList<>();
        LocalDate cursor = range.from();
        while (!cursor.isAfter(range.to())) {
            LocalDate bucketStart;
            LocalDate bucketEnd;
            switch (grain) {
                case "DAY" -> {
                    bucketStart = cursor;
                    bucketEnd = cursor;
                }
                case "WEEK" -> {
                    bucketStart = cursor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    bucketEnd = bucketStart.plusDays(6);
                }
                case "MONTH" -> {
                    bucketStart = cursor.withDayOfMonth(1);
                    bucketEnd = cursor.with(TemporalAdjusters.lastDayOfMonth());
                }
                default -> throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "grain 不合法");
            }
            LocalDate clippedStart = bucketStart.isBefore(range.from()) ? range.from() : bucketStart;
            LocalDate clippedEnd = bucketEnd.isAfter(range.to()) ? range.to() : bucketEnd;
            buckets.add(new Window(clippedStart, clippedEnd));
            cursor = clippedEnd.plusDays(1);
        }
        return buckets;
    }

    static Instant dueEnd(LocalDate dueDate) {
        return dueDate.atTime(23, 59, 59, 999_000_000).atZone(ZONE).toInstant();
    }
}
