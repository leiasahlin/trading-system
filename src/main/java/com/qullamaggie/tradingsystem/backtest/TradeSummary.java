package com.qullamaggie.tradingsystem.backtest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Win rate, average win and loss, and expectancy for a group of closed trades,
 * all in R. Expectancy E = W x avgWin - L x avgLoss, which equals the average R
 * of all trades when every non-win counts as a loss.
 */
public record TradeSummary(
        int trades,
        int wins,
        BigDecimal winRate,       // 0-1
        BigDecimal avgWinR,
        BigDecimal avgLossR,      // negative or zero
        BigDecimal expectancyR,
        BigDecimal totalR
) {
    /** Summarises the closed trades; trades still open at the end are left out. */
    public static TradeSummary of(List<SimulatedTrade> all) {
        List<SimulatedTrade> closed = all.stream()
                .filter(t -> t.exitReason() != ExitReason.OPEN_AT_END)
                .toList();

        List<SimulatedTrade> winners = closed.stream().filter(SimulatedTrade::isWin).toList();
        List<SimulatedTrade> losers = closed.stream().filter(t -> !t.isWin()).toList();

        BigDecimal totalR = sumR(closed);

        return new TradeSummary(
                closed.size(),
                winners.size(),
                ratio(winners.size(), closed.size()),
                average(sumR(winners), winners.size()),
                average(sumR(losers), losers.size()),
                average(totalR, closed.size()),
                totalR);
    }

    private static BigDecimal sumR(List<SimulatedTrade> trades) {
        return trades.stream()
                .map(SimulatedTrade::resultR)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Average, or zero for an empty group, so a year without trades doesn't crash. */
    private static BigDecimal average(BigDecimal sum, int count) {
        if (count == 0) {
            return BigDecimal.ZERO;
        }
        return sum.divide(BigDecimal.valueOf(count), 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal ratio(int part, int whole) {
        return average(BigDecimal.valueOf(part), whole);
    }
}