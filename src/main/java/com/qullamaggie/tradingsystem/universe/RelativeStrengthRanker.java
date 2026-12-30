package com.qullamaggie.tradingsystem.universe;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

/**
 * Ranks stocks by price change and picks the leaders. Pure calculation without
 * database access, so the live system and the backtest share the same rule.
 */
@Component
public class RelativeStrengthRanker {

    private final IndicatorCalculator calculator;
    private final RelativeStrengthConfig config;

    public RelativeStrengthRanker(IndicatorCalculator calculator, RelativeStrengthConfig config) {
        this.calculator = calculator;
        this.config = config;
    }

    /**
     * Symbols in the top percentile of at least one window. When the ranking is
     * disabled every stock counts as a leader, so the requirement is skipped.
     *
     * @param history prices per symbol, oldest first
     */
    public Set<String> findLeaders(Map<String, List<DailyPrice>> history) {
        if (!config.enabled()) {
            return new HashSet<>(history.keySet());
        }
        Set<String> leaders = new HashSet<>();
        for (int window : config.lookbackDays()) {
            leaders.addAll(topPerformers(history, window));
        }
        return leaders;
    }

    private List<String> topPerformers(Map<String, List<DailyPrice>> history, int window) {
        record Ranked(String symbol, BigDecimal change) {}

        List<Ranked> ranked = new ArrayList<>();
        for (Map.Entry<String, List<DailyPrice>> entry : history.entrySet()) {
            List<DailyPrice> prices = entry.getValue();
            if (prices.size() < window) {
                continue;   // för kort historik för det här fönstret
            }
            BigDecimal change = calculator.calculatePriceChange(
                    prices.subList(prices.size() - window, prices.size()));
            if (change != null) {
                ranked.add(new Ranked(entry.getKey(), change));
            }
        }

        ranked.sort(Comparator.comparing(Ranked::change).reversed());
        int cutoff = (int) Math.ceil(ranked.size() * config.topPercentile().doubleValue());
        return ranked.stream().limit(cutoff).map(Ranked::symbol).toList();
    }
}
