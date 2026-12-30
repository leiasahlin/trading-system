package com.qullamaggie.tradingsystem.data.service;

import com.qullamaggie.tradingsystem.data.dto.StockSplit;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Detects and corrects unadjusted split history. The provider delivers raw
 * prices, so a reverse split leaves an artificial jump that would otherwise be
 * read as an enormous price move.
 */
@Component
public class SplitAdjuster {

    /** A day-over-day change this large is a split rather than a real move. */
    private static final BigDecimal SUSPECT_CHANGE_FACTOR = BigDecimal.valueOf(2);
    private static final int MAX_DATE_OFFSET_DAYS = 10;
    /** Hur nära splitkvoten ett hopp på en annan dag måste ligga, ca 15 %. */
    private static final double MAX_LOG_DISTANCE = 0.15;
    /** En större uppgång än så på en dag är ett datafel eller ett annat bolag. */
    private static final double MAX_REAL_JUMP = 10;

    /**
     * True if any two consecutive closes differ by more than the suspect factor
     * in either direction. Cheap pre-check so split data is only fetched for the
     * few stocks that need it.
     *
     * @param prices oldest first
     */
    public boolean looksLikeSplit(List<DailyPrice> prices) {
        for (int i = 1; i < prices.size(); i++) {
            BigDecimal previous = prices.get(i - 1).getClose();
            BigDecimal current = prices.get(i).getClose();
            if (previous == null || current == null || previous.signum() == 0) {
                continue;
            }
            BigDecimal factor = current.divide(previous, 4, RoundingMode.HALF_UP);
            if (factor.compareTo(SUSPECT_CHANGE_FACTOR) > 0
                    || factor.compareTo(BigDecimal.ONE.divide(SUSPECT_CHANGE_FACTOR, 4, RoundingMode.HALF_UP)) < 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if the split is still visible as a jump in the prices, i.e. the
     * provider has not adjusted for it. Prices are oldest first.
     */
    public boolean needsAdjustment(List<DailyPrice> prices, StockSplit split) {
        DailyPrice before = null;   // sista dagen före splitten
        DailyPrice after = null;    // första dagen från och med splitten

        for (DailyPrice price : prices) {
            if (price.getDate().isBefore(split.date())) {
                before = price;
            } else if (after == null) {
                after = price;
            }
        }
        if (before == null || after == null) {
            return false;   // går inte att avgöra
        }

        double factor = after.getClose().doubleValue() / before.getClose().doubleValue();
        double distanceToSplit = Math.abs(Math.log(factor / split.ratio().doubleValue()));
        double distanceToNoSplit = Math.abs(Math.log(factor));
        return distanceToSplit < distanceToNoSplit;
    }

    /**
     * Finds the split in the prices if it has not been adjusted for, dated to the
     * day the jump actually shows. Empty if the prices are already adjusted.
     */
    public Optional<StockSplit> findRawSplit(List<DailyPrice> prices, StockSplit split) {
        if (needsAdjustment(prices, split)) {
            return Optional.of(split);   // hoppet ligger på angivet datum
        }

        // Små splittar liknar vanliga kursrörelser, så de söks bara på rätt dag
        double ratio = split.ratio().doubleValue();
        if (Math.abs(Math.log(ratio)) < Math.log(2)) {
            return Optional.empty();
        }

        for (int i = 1; i < prices.size(); i++) {
            LocalDate day = prices.get(i).getDate();
            if (Math.abs(ChronoUnit.DAYS.between(split.date(), day)) > MAX_DATE_OFFSET_DAYS) {
                continue;
            }
            double factor = prices.get(i).getClose().doubleValue()
                    / prices.get(i - 1).getClose().doubleValue();
            if (Math.abs(Math.log(factor / ratio)) < MAX_LOG_DISTANCE) {
                return Optional.of(new StockSplit(day, split.ratio()));
            }
        }
        return Optional.empty();
    }

    /**
     * Drops everything before the last jump that is too large to be real. Run after
     * adjust(), so splits are already accounted for: what remains is a reused ticker
     * or history the provider never rescaled.
     */
    public List<DailyPrice> trimBeforeUnexplainedJump(List<DailyPrice> prices) {
        int start = 0;   // första raden vi behåller
        for (int i = 1; i < prices.size(); i++) {
            double factor = prices.get(i).getClose().doubleValue()
                    / prices.get(i - 1).getClose().doubleValue();
            if (factor > MAX_REAL_JUMP) {
                start = i;
            }
        }
        return new ArrayList<>(prices.subList(start, prices.size()));
    }

    /**
     * Applies each split to the prices dated before it: prices are multiplied by
     * the ratio and volumes divided, bringing the history onto today's scale.
     */
    public void adjust(List<DailyPrice> prices, List<StockSplit> splits) {
        for (StockSplit split : splits) {
            for (DailyPrice price : prices) {
                if (price.getDate().isBefore(split.date())) {
                    price.setOpen(scale(price.getOpen(), split.ratio()));
                    price.setHigh(scale(price.getHigh(), split.ratio()));
                    price.setLow(scale(price.getLow(), split.ratio()));
                    price.setClose(scale(price.getClose(), split.ratio()));
                    price.setVolume(BigDecimal.valueOf(price.getVolume())
                            .divide(split.ratio(), 0, RoundingMode.HALF_UP).longValue());
                }
            }
        }
    }

    private BigDecimal scale(BigDecimal value, BigDecimal ratio) {
        return value.multiply(ratio).setScale(4, RoundingMode.HALF_UP);
    }
}