package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.ExitReason;
import com.qullamaggie.tradingsystem.backtest.SimulatedTrade;
import com.qullamaggie.tradingsystem.backtest.TradeSummary;
import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class TradeSummaryTest {

    @Test
    void methodologyExampleShouldGivePlusPointThreeFiveR() {
        // From the methodology document: 30 % winners at +3.5R, 70 % losers at -1R
        // E = 0.30 x 3.5 - 0.70 x 1.0 = +0.35R
        List<SimulatedTrade> trades = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            trades.add(trade(3.5, ExitReason.MA_EXIT));
        }
        for (int i = 0; i < 7; i++) {
            trades.add(trade(-1, ExitReason.INITIAL_STOP));
        }

        TradeSummary summary = TradeSummary.of(trades);

        assertEquals(10, summary.trades());
        assertEquals(3, summary.wins());
        assertBig(0.3, summary.winRate());
        assertBig(3.5, summary.avgWinR());
        assertBig(-1, summary.avgLossR());
        assertBig(0.35, summary.expectancyR());
        assertBig(3.5, summary.totalR());        // 3 x 3.5 - 7 x 1
    }

    @Test
    void tradesStillOpenShouldBeLeftOut() {
        TradeSummary summary = TradeSummary.of(List.of(
                trade(2, ExitReason.MA_EXIT),
                trade(-1, ExitReason.INITIAL_STOP),
                trade(8, ExitReason.OPEN_AT_END)));    // not counted

        assertEquals(2, summary.trades());
        assertBig(1, summary.totalR());
        assertBig(0.5, summary.expectancyR());
    }

    @Test
    void zeroRTradeShouldCountAsLossNotWin() {
        // Stopped at breakeven without a profitable trim: exactly 0R
        TradeSummary summary = TradeSummary.of(List.of(
                trade(2, ExitReason.MA_EXIT),
                trade(0, ExitReason.BREAKEVEN_STOP)));

        assertEquals(1, summary.wins());
        assertBig(0.5, summary.winRate());
        assertBig(0, summary.avgLossR());
        assertBig(1, summary.expectancyR());
    }

    @Test
    void emptyGroupShouldGiveZerosInsteadOfCrashing() {
        TradeSummary summary = TradeSummary.of(List.of());

        assertEquals(0, summary.trades());
        assertBig(0, summary.winRate());
        assertBig(0, summary.expectancyR());
    }

    @Test
    void onlyWinnersShouldGiveZeroAverageLoss() {
        TradeSummary summary = TradeSummary.of(List.of(
                trade(1.5, ExitReason.MA_EXIT),
                trade(2.5, ExitReason.BREAKEVEN_STOP)));

        assertBig(1, summary.winRate());
        assertBig(2, summary.avgWinR());
        assertBig(0, summary.avgLossR());
    }

    private SimulatedTrade trade(double r, ExitReason reason) {
        LocalDate day = LocalDate.of(2021, 3, 1);
        return new SimulatedTrade("TEST", RegimeStatus.RISK_ON, day, day.plusDays(1),
                BigDecimal.valueOf(100), BigDecimal.valueOf(96), false,
                day.plusDays(10), reason, BigDecimal.valueOf(r));
    }

    private void assertBig(double expected, BigDecimal actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual),
                "Expected " + expected + " but was " + actual);
    }
}