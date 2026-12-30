package com.teamtask.stats;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class AiCalculator {

    private AiCalculator() {
    }

    static AiOverviewResponse overview(
            StatsWindows.Window window,
            List<StatsRows.LlmUsageStatRow> usage,
            List<StatsRows.AiTraceStatRow> traces) {
        Map<String, Integer> byMode = new LinkedHashMap<>();
        byMode.put("LIVE", 0);
        byMode.put("RECORD", 0);
        byMode.put("REPLAY", 0);
        byMode.put("MOCK", 0);
        int realCalls = 0;
        int realOk = 0;
        long inputTokens = 0;
        long outputTokens = 0;
        BigDecimal cost = BigDecimal.ZERO;
        Map<String, Integer> degradation = new TreeMap<>();
        Map<String, ModelAcc> models = new LinkedHashMap<>();
        for (StatsRows.LlmUsageStatRow row : usage) {
            byMode.compute(row.callMode(), (key, value) -> value == null ? 1 : value + 1);
            if (!row.realModelCall()) {
                continue;
            }
            realCalls++;
            if (row.realModelOk()) {
                realOk++;
            }
            inputTokens += row.inputTokens();
            outputTokens += row.outputTokens();
            cost = cost.add(row.cost());
            if (row.degradeReason() != null) {
                degradation.merge(row.degradeReason(), 1, Integer::sum);
            }
            models.computeIfAbsent(row.logicalModel(), key -> new ModelAcc()).add(row);
        }
        List<Integer> latencies = latencies(traces);
        List<AiModelSlice> slices = new ArrayList<>();
        for (Map.Entry<String, ModelAcc> entry : models.entrySet()) {
            slices.add(entry.getValue().slice(entry.getKey()));
        }
        return new AiOverviewResponse(
                window.from().toString(),
                window.to().toString(),
                usage.size(),
                byMode,
                realCalls,
                realOk,
                rate(realCalls, realOk),
                inputTokens,
                outputTokens,
                money(cost),
                percentileInt(latencies, 50),
                percentileInt(latencies, 95),
                degradation,
                slices);
    }

    static AiTrendPoint trend(
            StatsWindows.Window window,
            List<StatsRows.LlmUsageStatRow> usage,
            List<StatsRows.AiTraceStatRow> traces) {
        AiOverviewResponse overview = overview(window, usage, traces);
        return new AiTrendPoint(
                window.from().toString(),
                window.to().toString(),
                overview.callVolume(),
                overview.realModelCalls(),
                overview.realModelOk(),
                overview.realModelSuccessRate(),
                overview.inputTokens(),
                overview.outputTokens(),
                overview.costCny(),
                overview.latencyP50Ms(),
                overview.latencyP95Ms());
    }

    static List<StatsRows.LlmUsageStatRow> inWindow(
            List<StatsRows.LlmUsageStatRow> usage, StatsWindows.Window window) {
        return usage.stream().filter(row -> window.contains(row.startedAt())).toList();
    }

    static List<StatsRows.AiTraceStatRow> tracesInWindow(
            List<StatsRows.AiTraceStatRow> traces, StatsWindows.Window window) {
        return traces.stream().filter(row -> window.contains(row.startedAt())).toList();
    }

    private static List<Integer> latencies(List<StatsRows.AiTraceStatRow> traces) {
        List<Integer> values = new ArrayList<>();
        for (StatsRows.AiTraceStatRow trace : traces) {
            if (!trace.replay() && trace.durationMs() != null) {
                values.add(trace.durationMs());
            }
        }
        return values;
    }

    private static Double rate(int denominator, int numerator) {
        if (denominator <= 0) {
            return null;
        }
        return (double) numerator / (double) denominator;
    }

    private static Integer percentileInt(List<Integer> values, double percentile) {
        if (values.isEmpty()) {
            return null;
        }
        List<Double> doubles = values.stream().map(Integer::doubleValue).toList();
        Double value = Percentiles.nearestRank(doubles, percentile);
        return value == null ? null : (int) Math.round(value);
    }

    private static String money(BigDecimal cost) {
        return cost.setScale(6, RoundingMode.HALF_UP).toPlainString();
    }

    private static final class ModelAcc {
        private int realCalls;
        private int realOk;
        private long inputTokens;
        private long outputTokens;
        private BigDecimal cost = BigDecimal.ZERO;

        void add(StatsRows.LlmUsageStatRow row) {
            realCalls++;
            if (row.realModelOk()) {
                realOk++;
            }
            inputTokens += row.inputTokens();
            outputTokens += row.outputTokens();
            cost = cost.add(row.cost());
        }

        AiModelSlice slice(String logicalModel) {
            return new AiModelSlice(
                    logicalModel,
                    LogicalModels.displayName(logicalModel),
                    realCalls,
                    realOk,
                    rate(realCalls, realOk),
                    inputTokens,
                    outputTokens,
                    money(cost));
        }
    }
}
