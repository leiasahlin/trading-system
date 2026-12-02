package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.data.entity.Position;
import com.qullamaggie.tradingsystem.data.entity.Transaction;
import com.qullamaggie.tradingsystem.data.entity.TransactionType;
import com.qullamaggie.tradingsystem.portfolio.PositionSummary;
import com.qullamaggie.tradingsystem.portfolio.SellRuleConfig;
import com.qullamaggie.tradingsystem.portfolio.SellRuleEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SellRuleEvaluatorTest {
    private SellRuleEvaluator evaluator;
    private Position position;
    private static final LocalDate ENTRY_DATE = LocalDate.of(2026, 1, 5);

    @BeforeEach
    void setUp() {
        evaluator = new SellRuleEvaluator(new SellRuleConfig(BigDecimal.valueOf(2), 3, 5, 10));
        position = new Position();
        position.setInitialStopPrice(BigDecimal.valueOf(289));
        position.setStopPrice(BigDecimal.valueOf(289));
        position.setOpenedAt(ENTRY_DATE.atStartOfDay());
    }

    private Transaction transaction(TransactionType type, int shares, BigDecimal price, LocalDateTime executedAt) {
        Transaction t = new Transaction();
        t.setType(type);
        t.setShares(shares);
        t.setPrice(price);
        t.setExecutedAt(executedAt);
        return t;
    }

    private PositionSummary summaryWithR(BigDecimal currentR) {
        return new PositionSummary(
                BigDecimal.valueOf(305), BigDecimal.valueOf(320), 200,
                BigDecimal.ZERO, BigDecimal.ZERO, currentR);
    }

    // --- shouldMoveStopToBreakeven (befintliga tester, oförändrade) ---

    @Test
    void noPartialSell_stopNotMoved_returnsFalse() {
        List<Transaction> transactions = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31))
        );
        assertFalse(evaluator.shouldMoveStopToBreakeven(position, transactions));
    }

    @Test
    void noPartialSell_stopAlreadyMoved_returnsFalse() {
        position.setStopPrice(BigDecimal.valueOf(305));
        List<Transaction> transactions = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31))
        );
        assertFalse(evaluator.shouldMoveStopToBreakeven(position, transactions));
    }

    @Test
    void partialSell_stopNotMoved_returnsTrue() {
        List<Transaction> transactions = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31)),
                transaction(TransactionType.SELL, 100, BigDecimal.valueOf(320), LocalDateTime.of(2026, 1, 8, 15, 0))
        );
        assertTrue(evaluator.shouldMoveStopToBreakeven(position, transactions));
    }

    @Test
    void partialSell_stopAlreadyMoved_returnsFalse() {
        position.setStopPrice(BigDecimal.valueOf(305));
        List<Transaction> transactions = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31)),
                transaction(TransactionType.SELL, 100, BigDecimal.valueOf(320), LocalDateTime.of(2026, 1, 8, 15, 0))
        );
        assertFalse(evaluator.shouldMoveStopToBreakeven(position, transactions));
    }

    // --- shouldTrim ---
    // Rule: trim when R >= 2, or when held 3-5 trading days AND in profit

    @Test
    void alreadyTrimmed_returnsFalse_regardlessOfRAndDays() {
        List<Transaction> transactions = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31)),
                transaction(TransactionType.SELL, 100, BigDecimal.valueOf(320), LocalDateTime.of(2026, 1, 8, 15, 0))
        );
        // R=5 and 4 days would otherwise satisfy both rules
        assertFalse(evaluator.shouldTrim(position, transactions, summaryWithR(BigDecimal.valueOf(5)), 4));
    }

    @Test
    void rReached_onFirstDay_returnsTrue_becauseRAloneSuffices() {
        assertTrue(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(2)), 1));
    }

    @Test
    void rReached_afterDayWindow_returnsTrue() {
        assertTrue(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(2.5)), 8));
    }

    @Test
    void inProfit_withinDayWindow_returnsTrue() {
        assertTrue(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(0.5)), 4));
    }

    @Test
    void losing_withinDayWindow_returnsFalse_becauseTimeRuleNeedsProfit() {
        // A losing position is never trimmed on time; the initial stop protects it
        assertFalse(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(-0.4)), 4));
    }

    @Test
    void breakeven_withinDayWindow_returnsFalse_becauseZeroIsNotProfit() {
        assertFalse(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.ZERO), 4));
    }

    @Test
    void inProfit_beforeDayWindow_returnsFalse() {
        assertFalse(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(1)), 2));
    }

    @Test
    void inProfit_afterDayWindow_returnsFalse() {
        assertFalse(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(1)), 6));
    }

    @Test
    void exactlyMinDaysHeld_isInclusive_returnsTrue() {
        assertTrue(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(1)), 3));
    }

    @Test
    void exactlyMaxDaysHeld_isInclusive_returnsTrue() {
        assertTrue(evaluator.shouldTrim(position, List.of(), summaryWithR(BigDecimal.valueOf(1)), 5));
    }

    // --- calculateNewTrailingStop ---

    @Test
    void notYetPastBreakeven_returnsEmpty_regardlessOfMaValue() {
        Optional<BigDecimal> result = evaluator.calculateNewTrailingStop(position, BigDecimal.valueOf(310));

        assertTrue(result.isEmpty());
    }

    @Test
    void pastBreakeven_maLowerThanCurrentStop_returnsEmpty() {
        position.setStopPrice(BigDecimal.valueOf(305)); // already moved to breakeven

        Optional<BigDecimal> result = evaluator.calculateNewTrailingStop(position, BigDecimal.valueOf(300));

        assertTrue(result.isEmpty());
    }

    @Test
    void pastBreakeven_maEqualToCurrentStop_returnsEmpty() {
        position.setStopPrice(BigDecimal.valueOf(305));

        Optional<BigDecimal> result = evaluator.calculateNewTrailingStop(position, BigDecimal.valueOf(305));

        assertTrue(result.isEmpty());
    }

    @Test
    void pastBreakeven_maHigherThanCurrentStop_returnsNewStopValue() {
        position.setStopPrice(BigDecimal.valueOf(305));

        Optional<BigDecimal> result = evaluator.calculateNewTrailingStop(position, BigDecimal.valueOf(315));

        assertTrue(result.isPresent());
        assertEquals(0, BigDecimal.valueOf(315).compareTo(result.get()));
    }

// --- shouldExit ---

    private List<Transaction> trimmed() {
        return List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31)),
                transaction(TransactionType.SELL, 100, BigDecimal.valueOf(320), LocalDateTime.of(2026, 1, 8, 15, 0)));
    }

    @Test
    void afterTrim_closeBelowMa_returnsTrue() {
        assertTrue(evaluator.shouldExit(trimmed(), BigDecimal.valueOf(315), BigDecimal.valueOf(310)));
    }

    @Test
    void afterTrim_closeAboveMa_returnsFalse() {
        assertFalse(evaluator.shouldExit(trimmed(), BigDecimal.valueOf(315), BigDecimal.valueOf(320)));
    }

    @Test
    void afterTrim_closeEqualsMa_returnsFalse() {
        assertFalse(evaluator.shouldExit(trimmed(), BigDecimal.valueOf(315), BigDecimal.valueOf(315)));
    }

    @Test
    void beforeTrim_closeBelowMa_returnsFalse() {
        // Dag 1-2: en stängning under MA10 är inget säljskäl, den ursprungliga stoppen gäller
        List<Transaction> onlyBuy = List.of(
                transaction(TransactionType.BUY, 200, BigDecimal.valueOf(305), LocalDateTime.of(2026, 1, 5, 9, 31)));
        assertFalse(evaluator.shouldExit(onlyBuy, BigDecimal.valueOf(315), BigDecimal.valueOf(310)));
    }
}