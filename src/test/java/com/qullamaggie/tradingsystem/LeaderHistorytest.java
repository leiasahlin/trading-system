package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.LeaderHistory;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthConfig;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthRanker;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LeaderHistoryTest {

    private static final LocalDate JAN_2 = LocalDate.of(2024, 1, 2);
    private static final LocalDate JAN_3 = LocalDate.of(2024, 1, 3);
    private static final LocalDate JAN_4 = LocalDate.of(2024, 1, 4);
    private static final LocalDate JAN_5 = LocalDate.of(2024, 1, 5);

    // Fönster på 2 dagar, topp 50 % = en ledare av två aktier
    private final LeaderHistory leaderHistory = new LeaderHistory(new RelativeStrengthRanker(
            new IndicatorCalculator(),
            new RelativeStrengthConfig(true, List.of(2), new BigDecimal("0.5"))));

    @Test
    void ranksEachDayWithoutLookingAhead() {
        Map<LocalDate, Set<String>> leaders = leaderHistory.build(Map.of(
                        "A", List.of(price(JAN_2, "10"), price(JAN_3, "20"), price(JAN_4, "20"), price(JAN_5, "10")),
                        "B", List.of(price(JAN_2, "10"), price(JAN_3, "10"), price(JAN_4, "15"), price(JAN_5, "15"))),
                JAN_3);

        // A leder den 3:e, trots att B är starkast senare
        assertEquals(Map.of(JAN_3, Set.of("A"), JAN_4, Set.of("B"), JAN_5, Set.of("B")), leaders);
    }

    @Test
    void skipsStocksThatDidNotTradeThatDay() {
        Map<LocalDate, Set<String>> leaders = leaderHistory.build(Map.of(
                        "A", List.of(price(JAN_2, "10"), price(JAN_3, "10"), price(JAN_4, "10")),
                        "B", List.of(price(JAN_2, "10"), price(JAN_3, "20"))),   // saknar 4 jan
                JAN_3);

        assertEquals(Set.of("B"), leaders.get(JAN_3));
        assertEquals(Set.of("A"), leaders.get(JAN_4));
    }

    private static DailyPrice price(LocalDate date, String close) {
        DailyPrice p = new DailyPrice();
        p.setDate(date);
        p.setClose(new BigDecimal(close));
        return p;
    }
}