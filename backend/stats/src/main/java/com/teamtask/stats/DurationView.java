package com.teamtask.stats;

public record DurationView(
        int sampleSize,
        Double p50Hours,
        Double p85Hours
) {
}
