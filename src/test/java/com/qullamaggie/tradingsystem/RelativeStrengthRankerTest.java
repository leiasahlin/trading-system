package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthConfig;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthRanker;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RelativeStrengthRankerTest {

    // Under 2 dagar stiger A mest, under 3 dagar stiger B mest
    private final Map<String, List<DailyPrice>> history = Map.of(
            "A", prices("20", "10", "15"),
            "B", prices("10", "20", "21"),
            "C", prices("10", "10", "10"),
            "D", prices("10", "9", "8"));

    @Test
    void picksTheBestStockInEachWindow() {
        assertEquals(Set.of("A", "B"), ranker(true).findLeaders(history));
    }

    @Test
    void everyStockIsALeaderWhenDisabled() {
        assertEquals(Set.of("A", "B", "C", "D"), ranker(false).findLeaders(history));
    }

    private RelativeStrengthRanker ranker(boolean enabled) {
        return new RelativeStrengthRanker(new IndicatorCalculator(),
                new RelativeStrengthConfig(enabled, List.of(2, 3), new BigDecimal("0.25")));
    }

    private static List<DailyPrice> prices(String... closes) {
        return Arrays.stream(closes).map(close -> {
            DailyPrice p = new DailyPrice();
            p.setClose(new BigDecimal(close));
            return p;
        }).toList();
    }
}
