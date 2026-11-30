package com.teamtask.llmgw.usage;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

public final class PriceBands {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private PriceBands() {
    }

    public static String of(Instant instant) {
        ZonedDateTime local = instant.atZone(SHANGHAI);
        DayOfWeek day = local.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return "OFF_PEAK";
        }
        int hour = local.getHour();
        boolean peak = (hour >= 9 && hour < 12) || (hour >= 14 && hour < 18);
        return peak ? "PEAK" : "OFF_PEAK";
    }

    public static java.math.BigDecimal cost(String actualModel, String priceBand, int hit, int miss, int output) {
        return ProvisionalPriceBook.cost(actualModel, priceBand, hit, miss, output);
    }
}

final class ProvisionalPriceBook {

    private ProvisionalPriceBook() {
    }

    static BigDecimal cost(String actualModel, String priceBand, int hit, int miss, int output) {
        BigDecimal[] rate = rates(actualModel, priceBand);
        if (rate == null) {
            return BigDecimal.ZERO.setScale(6, RoundingMode.UNNECESSARY);
        }
        BigDecimal million = new BigDecimal("1000000");
        return rate[0].multiply(BigDecimal.valueOf(hit))
                .add(rate[1].multiply(BigDecimal.valueOf(miss)))
                .add(rate[2].multiply(BigDecimal.valueOf(output)))
                .divide(million, 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal[] rates(String model, String band) {
        boolean off = "OFF_PEAK".equals(band);
        if ("deepseek-flash".equals(model)) {
            return off
                    ? rates("0.02", "1", "4")
                    : rates("0.04", "2", "8");
        }
        if ("deepseek-v4-pro".equals(model)) {
            return off
                    ? rates("0.15", "4.5", "13.5")
                    : rates("0.30", "9", "27");
        }
        return null;
    }

    private static BigDecimal[] rates(String hit, String miss, String output) {
        return new BigDecimal[]{new BigDecimal(hit), new BigDecimal(miss), new BigDecimal(output)};
    }
}
