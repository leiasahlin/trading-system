package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.BacktestCsvWriter;
import com.qullamaggie.tradingsystem.backtest.BreakoutStats;
import com.qullamaggie.tradingsystem.backtest.ExitReason;
import com.qullamaggie.tradingsystem.backtest.SimulatedTrade;
import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class BacktestTradeCsvTest {

    @TempDir
    Path tempDir;

    private BacktestCsvWriter writer;
    private BreakoutStats stats;

    @BeforeEach
    void setUp() {
        writer = new BacktestCsvWriter();
        stats = new BreakoutStats();
        stats.recordTrades(List.of(
                trade("NVDA", RegimeStatus.RISK_ON, LocalDate.of(2020, 5, 14), true,
                        ExitReason.MA_EXIT, "1.375"),
                trade("TSLA", RegimeStatus.RISK_ON, LocalDate.of(2020, 6, 2), false,
                        ExitReason.INITIAL_STOP, "-1"),
                trade("AMD", RegimeStatus.RISK_ON, LocalDate.of(2021, 2, 1), false,
                        ExitReason.INITIAL_STOP, "-1"),
                trade("PLTR", RegimeStatus.RISK_OFF, LocalDate.of(2022, 3, 7), true,
                        ExitReason.BREAKEVEN_STOP, "0.5")));
    }

    @Test
    void tradesFileShouldHaveOneRowPerTradeWithDecimalCommas() throws Exception {
        Path file = writer.writeTrades(stats, tempDir.resolve("trades.csv"));

        List<String> lines = Files.readAllLines(file);
        assertEquals(5, lines.size());
        assertEquals("symbol;regime;signal_date;entry_date;entry_price;initial_stop;"
                + "trimmed;exit_date;exit_reason;result_r", lines.get(0));
        assertEquals("NVDA;RISK_ON;2020-05-14;2020-05-15;100,5;96;true;2020-05-25;MA_EXIT;1,375",
                lines.get(1));
    }

    @Test
    void tradeSummaryShouldGroupByRegimeAndYearWithTotals() throws Exception {
        Path file = writer.writeTradeSummary(stats, tempDir.resolve("trade-summary.csv"));

        List<String> lines = Files.readAllLines(file);
        assertEquals(List.of(
                "regime;year;trades;wins;win_rate;avg_win_r;avg_loss_r;expectancy_r;total_r",
                // RISK_ON sorts first, as it is listed first in the enum
                "RISK_ON;2020;2;1;0,5000;1,3750;-1,0000;0,1875;0,375",
                "RISK_ON;2021;1;0;0,0000;0;-1,0000;-1,0000;-1",
                "RISK_ON;ALL;3;1;0,3333;1,3750;-1,0000;-0,2083;-0,625",
                "RISK_OFF;2022;1;1;1,0000;0,5000;0;0,5000;0,5",
                "RISK_OFF;ALL;1;1;1,0000;0,5000;0;0,5000;0,5"), lines);
    }

    @Test
    void openTradesShouldBeListedButNotSummarised() throws Exception {
        stats.recordTrades(List.of(trade("SMCI", RegimeStatus.RISK_ON, LocalDate.of(2021, 5, 3),
                true, ExitReason.OPEN_AT_END, "12")));

        List<String> trades = Files.readAllLines(writer.writeTrades(stats, tempDir.resolve("t.csv")));
        List<String> summary = Files.readAllLines(
                writer.writeTradeSummary(stats, tempDir.resolve("s.csv")));

        assertTrue(trades.stream().anyMatch(l -> l.startsWith("SMCI;") && l.contains("OPEN_AT_END")));
        // The 2021 row still has one closed trade, the +12R open trade is left out
        assertTrue(summary.contains("RISK_ON;2021;1;0;0,0000;0;-1,0000;-1,0000;-1"));
    }

    private SimulatedTrade trade(String symbol, RegimeStatus regime, LocalDate signalDate,
                                 boolean trimmed, ExitReason reason, String r) {
        return new SimulatedTrade(symbol, regime, signalDate, signalDate.plusDays(1),
                new BigDecimal("100.5"), new BigDecimal("96"), trimmed,
                signalDate.plusDays(11), reason, new BigDecimal(r));
    }
}