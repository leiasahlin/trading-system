package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.*;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.indicators.service.IndicatorService;
import com.qullamaggie.tradingsystem.portfolio.PositionCalculator;
import com.qullamaggie.tradingsystem.portfolio.PositionSummary;
import com.qullamaggie.tradingsystem.portfolio.SellRuleConfig;
import com.qullamaggie.tradingsystem.portfolio.SellRuleEvaluator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Simulates one breakout trade from its signal day, using the same entry,
 * stop and sell rules as the live system.
 */
@Component
public class TradeSimulator {

    private static final int SHARES = 100;          // any number works, R doesn't depend on it
    private static final int TRIM_SHARES = SHARES / 2;

    private final IndicatorService indicatorService;
    private final SellRuleEvaluator sellRules;
    private final PositionCalculator positionCalculator;
    private final IndicatorCalculator calculator;
    private final SellRuleConfig sellConfig;

    public TradeSimulator(IndicatorService indicatorService, SellRuleEvaluator sellRules,
                          PositionCalculator positionCalculator, IndicatorCalculator calculator,
                          SellRuleConfig sellConfig) {
        this.indicatorService = indicatorService;
        this.sellRules = sellRules;
        this.positionCalculator = positionCalculator;
        this.calculator = calculator;
        this.sellConfig = sellConfig;
    }

    /** Where and at what price a simulated order was filled. */
    public record TradeEntry(int entryIndex, BigDecimal entryPrice, BigDecimal stop) {}

    /** Everything about one simulated trade that the helper methods need. */
    private record OpenTrade(String symbol, RegimeStatus regime, LocalDate signalDate,
                             LocalDate entryDate, TradeEntry entry, Position position,
                             List<Transaction> transactions) {}

    /**
     * The buy order is placed for the day after the signal, at the breakout
     * level (consolidation high), with the stop at the signal day's low.
     *
     * @param prices      oldest first
     * @param signalIndex position of the signal day in prices
     * @return the fill, or empty if the order wasn't filled or fails the ADR rule
     */
    public Optional<TradeEntry> findEntry(List<DailyPrice> prices, int signalIndex) {
        int entryIndex = signalIndex + 1;
        if (entryIndex >= prices.size()) {
            return Optional.empty();   // no next day in the data yet
        }

        Indicator signal = indicatorService.calculateIndicators(prices.subList(0, signalIndex + 1));
        BigDecimal level = signal.getConsolidationHigh();
        BigDecimal stop = prices.get(signalIndex).getLow();
        DailyPrice entryDay = prices.get(entryIndex);

        // Not filled: no breakout level, or the price never reached it
        if (level == null || entryDay.getHigh().compareTo(level) < 0) {
            return Optional.empty();
        }

        // A gap above the level is bought at the open
        BigDecimal entryPrice = entryDay.getOpen().max(level);

        // ADR rule: the stop may not be further away than the stock's ADR
        if (riskPercent(entryPrice, stop).compareTo(signal.getAdr20()) > 0) {
            return Optional.empty();
        }

        return Optional.of(new TradeEntry(entryIndex, entryPrice, stop));
    }

    /** Distance from entry down to the stop, in percent of the entry price. */
    private BigDecimal riskPercent(BigDecimal entryPrice, BigDecimal stop) {
        return entryPrice.subtract(stop)
                .divide(entryPrice, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
    }

    /** Why findEntry returned empty for this signal. Only call it when it did. */
    public EntryOutcome rejectionReason(List<DailyPrice> prices, int signalIndex) {
        if (signalIndex + 1 >= prices.size()) {
            return EntryOutcome.NO_NEXT_DAY;
        }
        Indicator signal = indicatorService.calculateIndicators(prices.subList(0, signalIndex + 1));
        BigDecimal level = signal.getConsolidationHigh();
        BigDecimal stop = prices.get(signalIndex).getLow();

        if (level == null) {
            return EntryOutcome.NOT_REACHED;
        }
        boolean reached = prices.get(signalIndex + 1).getHigh().compareTo(level) >= 0;

        if (riskPercent(level, stop).compareTo(signal.getAdr20()) > 0) {
            return reached ? EntryOutcome.MISSED_BREAKOUT : EntryOutcome.STOP_TOO_WIDE;
        }
        return reached ? EntryOutcome.GAP_TOO_WIDE : EntryOutcome.NOT_REACHED;
    }

    /**
     * Follows a filled trade day by day until it is closed or the data ends.
     * Morning: last evening's decisions are carried out at the open.
     * During the day: the stop. Evening: the live sell rules on the close.
     */
    public SimulatedTrade runTrade(String symbol, RegimeStatus regime, List<DailyPrice> prices,
                                   int signalIndex, TradeEntry entry) {
        LocalDate entryDate = prices.get(entry.entryIndex()).getDate();
        List<Transaction> transactions = new ArrayList<>();
        transactions.add(transaction(TransactionType.BUY, SHARES, entry.entryPrice(),
                entryDate.atTime(9, 30)));
        OpenTrade trade = new OpenTrade(symbol, regime, prices.get(signalIndex).getDate(),
                entryDate, entry, openPosition(entry), transactions);
        Position position = trade.position();

        boolean trimTomorrow = false;
        boolean exitTomorrow = false;

        for (int i = entry.entryIndex(); i < prices.size(); i++) {
            DailyPrice day = prices.get(i);
            LocalDateTime open = day.getDate().atTime(9, 30);

            // --- Morning (not on the entry day, the buy happens during that day) ---
            if (i > entry.entryIndex()) {
                if (exitTomorrow) {
                    return close(trade, day.getDate(), day.getOpen(), open, ExitReason.MA_EXIT);
                }
                if (day.getOpen().compareTo(position.getStopPrice()) <= 0) {
                    return close(trade, day.getDate(), day.getOpen(), open, stopReason(position));
                }
                if (trimTomorrow) {
                    transactions.add(transaction(TransactionType.SELL, TRIM_SHARES, day.getOpen(), open));
                    trimTomorrow = false;
                }
            }

            // --- During the day: the stop ---
            if (day.getLow().compareTo(position.getStopPrice()) <= 0) {
                return close(trade, day.getDate(), position.getStopPrice(),
                        day.getDate().atTime(12, 0), stopReason(position));
            }

            // --- Evening: the live sell rules on the close ---
            PositionSummary summary = positionCalculator.calculateSummary(position, transactions, day.getClose());

            if (sellRules.shouldMoveStopToBreakeven(position, transactions)) {
                position.setStopPrice(summary.averagePrice());
            }
            if (sellRules.shouldTrim(position, transactions, summary, i - entry.entryIndex())) {
                trimTomorrow = true;
            }
            if (sellRules.shouldExit(transactions, maOn(prices, i), day.getClose())) {
                exitTomorrow = true;
            }
        }

        // The data ended with the trade still open: value it at the last close
        DailyPrice last = prices.getLast();
        return close(trade, last.getDate(), last.getClose(), last.getDate().atTime(16, 0),
                ExitReason.OPEN_AT_END);
    }

    /** An in-memory position, never saved, so the live sell rules can judge it. */
    private Position openPosition(TradeEntry entry) {
        Position position = new Position();
        position.setSetupType(SetupType.BREAKOUT);
        position.setInitialStopPrice(entry.stop());
        position.setStopPrice(entry.stop());
        // Initial risk in dollars: what we lose if the initial stop is hit
        position.setInitialRisk(entry.entryPrice().subtract(entry.stop())
                .multiply(BigDecimal.valueOf(SHARES)));;
        return position;
    }

    private Transaction transaction(TransactionType type, int shares, BigDecimal price,
                                    LocalDateTime executedAt) {
        Transaction t = new Transaction();
        t.setType(type);
        t.setShares(shares);
        t.setPrice(price);
        t.setExecutedAt(executedAt);
        return t;
    }

    /** Simple moving average of the closes up to and including day i. */
    private BigDecimal maOn(List<DailyPrice> prices, int i) {
        List<BigDecimal> closes = prices.subList(i + 1 - sellConfig.maPeriod(), i + 1).stream()
                .map(DailyPrice::getClose).toList();
        return calculator.calculateMA(closes);
    }

    /** Sells what is left (unless the data ended) and builds the result in R. */
    private SimulatedTrade close(OpenTrade trade, LocalDate exitDate, BigDecimal exitPrice,
                                 LocalDateTime soldAt, ExitReason reason) {
        boolean trimmed = trade.transactions().stream()
                .anyMatch(t -> t.getType() == TransactionType.SELL);

        if (reason != ExitReason.OPEN_AT_END) {
            int remaining = positionCalculator
                    .calculateSummary(trade.position(), trade.transactions(), exitPrice)
                    .remainingShares();
            trade.transactions().add(transaction(TransactionType.SELL, remaining, exitPrice, soldAt));
        }

        // Realized plus (for an open trade) unrealized result, divided by the initial risk
        BigDecimal resultR = positionCalculator
                .calculateSummary(trade.position(), trade.transactions(), exitPrice)
                .currentR();

        return new SimulatedTrade(trade.symbol(), trade.regime(), trade.signalDate(),
                trade.entryDate(), trade.entry().entryPrice(), trade.entry().stop(),
                trimmed, exitDate, reason, resultR);
    }

    /** Initial stop if it was never moved, otherwise the breakeven stop. */
    private ExitReason stopReason(Position position) {
        return position.getStopPrice().compareTo(position.getInitialStopPrice()) == 0
                ? ExitReason.INITIAL_STOP
                : ExitReason.BREAKEVEN_STOP;
    }
}