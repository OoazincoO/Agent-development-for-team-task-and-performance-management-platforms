package com.teamtask.stats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Percentiles {

    private Percentiles() {
    }

    static Double nearestRank(List<Double> values, double percentile) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int rank = (int) Math.ceil(percentile / 100.0 * sorted.size());
        int index = Math.min(sorted.size(), Math.max(1, rank)) - 1;
        return sorted.get(index);
    }
}
