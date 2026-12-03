package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.Indicator;
import com.qullamaggie.tradingsystem.indicators.service.IndicatorService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * Simulates one breakout trade from its signal day, using the same entry,
 * stop and sell rules as the live system.
 */
@Component
public class TradeSimulator {

    /** Where and at what price a simulated order was filled. */
    public record TradeEntry(int entryIndex, BigDecimal entryPrice, BigDecimal stop) {}

    private final IndicatorService indicatorService;

    public TradeSimulator(IndicatorService indicatorService) {
        this.indicatorService = indicatorService;
    }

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
        BigDecimal riskPercent = entryPrice.subtract(stop)
                .divide(entryPrice, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        if (riskPercent.compareTo(signal.getAdr20()) > 0) {
            return Optional.empty();
        }

        return Optional.of(new TradeEntry(entryIndex, entryPrice, stop));
    }
}