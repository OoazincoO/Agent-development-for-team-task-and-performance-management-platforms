package com.teamtask.stats;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class EfficiencyCalculator {

    private static final Set<String> VOID_CLOSE = Set.of("CANCELLED", "DUPLICATE", "INVALID", "MERGED");
    private static final List<String> STATUSES = List.of(
            "TODO", "IN_PROGRESS", "PENDING_ACCEPT", "DONE", "CLOSED");

    private EfficiencyCalculator() {
    }

    static Map<String, Integer> statusBreakdown(List<StatsRows.TaskStatRow> tasks) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String status : STATUSES) {
            counts.put(status, 0);
        }
        for (StatsRows.TaskStatRow task : tasks) {
            counts.compute(task.status(), (key, value) -> value == null ? 1 : value + 1);
        }
        return counts;
    }

    static RateView completion(
            List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window, boolean baseline, Instant asOf) {
        int denominator = 0;
        int numerator = 0;
        for (StatsRows.TaskStatRow task : dueValid(tasks, window, baseline)) {
            denominator++;
            if (task.completedAt() != null && !task.completedAt().isAfter(asOf)) {
                numerator++;
            }
        }
        return RateView.of(denominator, numerator);
    }

    static RateView delay(
            List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window, boolean baseline, Instant asOf) {
        int denominator = 0;
        int numerator = 0;
        for (StatsRows.TaskStatRow task : dueValid(tasks, window, baseline)) {
            denominator++;
            if (delayed(task, baseline, asOf)) {
                numerator++;
            }
        }
        return RateView.of(denominator, numerator);
    }

    static int overdueOpen(List<StatsRows.TaskStatRow> tasks, LocalDate today) {
        int count = 0;
        for (StatsRows.TaskStatRow task : tasks) {
            if (("TODO".equals(task.status()) || "IN_PROGRESS".equals(task.status())
                    || "PENDING_ACCEPT".equals(task.status()))
                    && task.dueDate().isBefore(today)) {
                count++;
            }
        }
        return count;
    }

    static DeadlineChangeView deadlineChanges(
            List<StatsRows.TaskStatRow> tasks,
            List<StatsRows.DueChangeStatRow> changes,
            StatsWindows.Window window,
            boolean baseline) {
        Set<Long> dueValidIds = new LinkedHashSet<>();
        for (StatsRows.TaskStatRow task : dueValid(tasks, window, baseline)) {
            dueValidIds.add(task.id());
        }
        Set<Long> postponed = new LinkedHashSet<>();
        Set<Long> resets = new LinkedHashSet<>();
        Set<Long> other = new LinkedHashSet<>();
        Set<Long> visibleIds = new LinkedHashSet<>();
        for (StatsRows.TaskStatRow task : tasks) {
            visibleIds.add(task.id());
        }
        for (StatsRows.DueChangeStatRow change : changes) {
            if (!visibleIds.contains(change.taskId()) || !window.contains(change.occurredAt())) {
                continue;
            }
            if (change.baselineReset()) {
                resets.add(change.taskId());
            }
            if (change.postponed()) {
                postponed.add(change.taskId());
                if (!change.baselineReset()) {
                    other.add(change.taskId());
                }
            }
        }
        int denominator = dueValidIds.size();
        return new DeadlineChangeView(
                denominator,
                postponed.size(),
                resets.size(),
                other.size(),
                RateView.of(denominator, postponed.size()));
    }

    static DurationView leadTime(List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window) {
        List<Double> hours = new ArrayList<>();
        for (StatsRows.TaskStatRow task : completedIn(tasks, window)) {
            hours.add(hoursBetween(task.createdAt(), task.completedAt()));
        }
        return duration(hours);
    }

    static DurationView cycleTime(List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window) {
        List<Double> hours = new ArrayList<>();
        for (StatsRows.TaskStatRow task : completedIn(tasks, window)) {
            if (task.firstInProgressAt() != null) {
                hours.add(hoursBetween(task.firstInProgressAt(), task.completedAt()));
            }
        }
        return duration(hours);
    }

    static EfficiencyOverviewResponse overview(
            List<StatsRows.TaskStatRow> tasks,
            List<StatsRows.DueChangeStatRow> changes,
            StatsWindows.Window window,
            String dueBasis,
            Instant asOf,
            LocalDate today) {
        boolean baseline = "BASELINE".equals(dueBasis);
        return new EfficiencyOverviewResponse(
                window.from().toString(),
                window.to().toString(),
                dueBasis,
                statusBreakdown(tasks),
                completion(tasks, window, baseline, asOf),
                delay(tasks, window, baseline, asOf),
                overdueOpen(tasks, today),
                deadlineChanges(tasks, changes, window, baseline),
                leadTime(tasks, window),
                cycleTime(tasks, window));
    }

    private static List<StatsRows.TaskStatRow> dueValid(
            List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window, boolean baseline) {
        List<StatsRows.TaskStatRow> valid = new ArrayList<>();
        for (StatsRows.TaskStatRow task : tasks) {
            if (!task.leaf() || task.backfill() || voided(task)) {
                continue;
            }
            if (window.contains(task.dueOn(baseline))) {
                valid.add(task);
            }
        }
        return valid;
    }

    private static List<StatsRows.TaskStatRow> completedIn(
            List<StatsRows.TaskStatRow> tasks, StatsWindows.Window window) {
        List<StatsRows.TaskStatRow> completed = new ArrayList<>();
        for (StatsRows.TaskStatRow task : tasks) {
            if (task.completedAt() != null && window.contains(task.completedAt()) && !voided(task)) {
                completed.add(task);
            }
        }
        return completed;
    }

    private static boolean delayed(StatsRows.TaskStatRow task, boolean baseline, Instant asOf) {
        if ("ABANDONED".equals(task.closeReason())) {
            return true;
        }
        Instant dueEnd = StatsWindows.dueEnd(task.dueOn(baseline));
        if (task.completedAt() != null && !task.completedAt().isAfter(asOf)) {
            return task.acceptedSubmittedAt() != null && task.acceptedSubmittedAt().isAfter(dueEnd);
        }
        boolean pendingOnTime = "PENDING_ACCEPT".equals(task.status())
                && task.lastSubmittedAt() != null
                && !task.lastSubmittedAt().isAfter(dueEnd);
        return !pendingOnTime;
    }

    private static boolean voided(StatsRows.TaskStatRow task) {
        return "CLOSED".equals(task.status()) && VOID_CLOSE.contains(task.closeReason());
    }

    private static DurationView duration(List<Double> hours) {
        return new DurationView(hours.size(), Percentiles.nearestRank(hours, 50), Percentiles.nearestRank(hours, 85));
    }

    private static double hoursBetween(Instant start, Instant end) {
        return (end.toEpochMilli() - start.toEpochMilli()) / 3_600_000.0;
    }
}
