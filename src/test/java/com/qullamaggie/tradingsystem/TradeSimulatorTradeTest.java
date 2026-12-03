package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.ExitReason;
import com.qullamaggie.tradingsystem.backtest.SimulatedTrade;
import com.qullamaggie.tradingsystem.backtest.TradeSimulator;
import com.qullamaggie.tradingsystem.backtest.TradeSimulator.TradeEntry;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.indicators.service.IndicatorService;
import com.qullamaggie.tradingsystem.portfolio.PositionCalculator;
import com.qullamaggie.tradingsystem.portfolio.SellRuleConfig;
import com.qullamaggie.tradingsystem.portfolio.SellRuleEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * Follows hand-made trades day by day. Every trade: bought at 100 on day 20
 * with the stop at 96, so 1R = 4 dollars per share. Days 0-19 close at 100,
 * which makes MA10 easy to work out by hand.
 */
public class TradeSimulatorTradeTest {

    private static final LocalDate START = LocalDate.of(2021, 3, 1);
    private static final int SIGNAL = 19;
    private static final int ENTRY = 20;

    private TradeSimulator simulator;
    private List<DailyPrice> prices;
    private TradeEntry entry;

    @BeforeEach
    void setUp() {
        SellRuleConfig config = new SellRuleConfig(BigDecimal.valueOf(2), 3, 5, 10);
        // The real live sell rules and position maths, only indicators are mocked
        simulator = new TradeSimulator(mock(IndicatorService.class), new SellRuleEvaluator(config),
                new PositionCalculator(), new IndicatorCalculator(), config);

        prices = new ArrayList<>();
        for (int day = 0; day <= SIGNAL; day++) {
            prices.add(bar(day, 100, 100.5, 99.5, 100));
        }
        entry = new TradeEntry(ENTRY, BigDecimal.valueOf(100), BigDecimal.valueOf(96));
    }

    @Test
    void stopHitOnEntryDayShouldLoseOneR() {
        prices.add(bar(20, 99, 101, 95, 97));            // low 95 reaches the stop 96

        SimulatedTrade trade = run();

        assertEquals(ExitReason.INITIAL_STOP, trade.exitReason());
        assertEquals(prices.get(20).getDate(), trade.exitDate());
        assertR(-1, trade);
        assertFalse(trade.trimmed());
        assertFalse(trade.isWin());
    }

    @Test
    void gapBelowStopShouldBeSoldAtTheOpenAndLoseMoreThanOneR() {
        prices.add(bar(20, 99, 101, 98, 99));
        prices.add(bar(21, 94, 95, 92, 93));              // opens at 94, below the stop

        SimulatedTrade trade = run();

        assertEquals(ExitReason.INITIAL_STOP, trade.exitReason());
        assertR(-1.5, trade);                              // (94 - 100) / 4
    }

    @Test
    void twoRShouldTrimNextOpenThenExitOnCloseBelowMa() {
        prices.add(bar(20, 99, 108.5, 99.5, 108));        // close 108 = +2R -> trim tomorrow
        prices.add(bar(21, 109, 112, 107, 111));          // trim 50 at 109; stop -> 100 tonight
        prices.add(bar(22, 110, 110.5, 105, 106));        // MA10 102.5, close above
        prices.add(bar(23, 104, 104.5, 100.5, 101));      // MA10 102.6, close below -> exit tomorrow
        prices.add(bar(24, 102, 103, 101, 102.5));        // sell the rest at the open, 102

        SimulatedTrade trade = run();

        assertTrue(trade.trimmed());
        assertEquals(ExitReason.MA_EXIT, trade.exitReason());
        assertEquals(prices.get(24).getDate(), trade.exitDate());
        // 50 x (109-100) + 50 x (102-100) = 550 dollars, risk 400 -> 1.375R
        assertR(1.375, trade);
        assertTrue(trade.isWin());
    }

    @Test
    void profitableTradeShouldTrimOnTimeThenStopAtBreakeven() {
        prices.add(bar(20, 99, 101.5, 99, 101));          // day 0
        prices.add(bar(21, 101, 102, 100.5, 101.5));      // day 1
        prices.add(bar(22, 101.5, 102.5, 101, 102));      // day 2
        prices.add(bar(23, 102, 102.5, 101.5, 102));      // day 3, +0.5R -> trim tomorrow
        prices.add(bar(24, 102, 102.5, 101, 101.5));      // trim 50 at 102; stop -> 100 tonight
        prices.add(bar(25, 101, 101.5, 99.5, 100));       // low 99.5 reaches breakeven 100

        SimulatedTrade trade = run();

        assertTrue(trade.trimmed());
        assertEquals(ExitReason.BREAKEVEN_STOP, trade.exitReason());
        // 50 x (102-100) + 50 x (100-100) = 100 dollars -> 0.25R
        assertR(0.25, trade);
    }

    @Test
    void losingTradeShouldNotBeTrimmedOnTime() {
        prices.add(bar(20, 99, 101, 98.5, 99));           // day 0, losing
        prices.add(bar(21, 99, 99.5, 98, 98.5));
        prices.add(bar(22, 98.5, 99, 97.5, 98));
        prices.add(bar(23, 98, 98.5, 97, 98));            // day 3, still losing: no trim
        prices.add(bar(24, 98, 98.5, 97, 97.5));
        prices.add(bar(25, 97.5, 98.5, 97, 98));          // day 5, still losing: no trim

        SimulatedTrade trade = run();

        assertFalse(trade.trimmed());
        assertEquals(ExitReason.OPEN_AT_END, trade.exitReason());
        // Valued at the last close: (98 - 100) / 4
        assertR(-0.5, trade);
    }

    @Test
    void stopShouldStayAtBreakevenWhenMaRises() {
        prices.add(bar(20, 99, 108.5, 99.5, 108));        // +2R -> trim tomorrow
        prices.add(bar(21, 109, 112, 107, 111));          // trim; stop -> 100
        prices.add(bar(22, 111, 114, 110, 113));
        prices.add(bar(23, 113, 116, 112, 115));
        // MA10 is about 106 today. The dip to 103 goes below the MA during the day,
        // but stays above the breakeven stop 100, and the close 114 is above the MA.
        // The old trailing stop at the MA would have sold here; the close rule must not
        prices.add(bar(24, 114, 115, 103, 114));

        SimulatedTrade trade = run();

        assertEquals(ExitReason.OPEN_AT_END, trade.exitReason());
        assertTrue(trade.trimmed());
    }

    @Test
    void signalAndEntryDatesShouldBeRecorded() {
        prices.add(bar(20, 99, 101, 95, 97));

        SimulatedTrade trade = run();

        assertEquals("TEST", trade.symbol());
        assertEquals(RegimeStatus.RISK_ON, trade.regime());
        assertEquals(prices.get(SIGNAL).getDate(), trade.signalDate());
        assertEquals(prices.get(ENTRY).getDate(), trade.entryDate());
        assertEquals(0, BigDecimal.valueOf(96).compareTo(trade.initialStop()));
    }

    private SimulatedTrade run() {
        return simulator.runTrade("TEST", RegimeStatus.RISK_ON, prices, SIGNAL, entry);
    }

    private void assertR(double expected, SimulatedTrade trade) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(trade.resultR().stripTrailingZeros()),
                "Expected " + expected + "R but was " + trade.resultR());
    }

    private DailyPrice bar(int day, double open, double high, double low, double close) {
        DailyPrice p = new DailyPrice();
        p.setDate(START.plusDays(day));
        p.setOpen(BigDecimal.valueOf(open));
        p.setHigh(BigDecimal.valueOf(high));
        p.setLow(BigDecimal.valueOf(low));
        p.setClose(BigDecimal.valueOf(close));
        return p;
    }
}