package com.teamtask.stats;

public record RateView(
        int denominator,
        int numerator,
        Double rate,
        boolean sampleInsufficient
) {

    static RateView of(int denominator, int numerator) {
        boolean insufficient = denominator < 5;
        Double rate = insufficient || denominator == 0 ? null : (double) numerator / (double) denominator;
        return new RateView(denominator, numerator, rate, insufficient);
    }
}
