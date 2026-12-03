package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One simulated breakout trade, from signal to exit, measured in R. */
public record SimulatedTrade(
        String symbol,
        RegimeStatus regime,     // market regime on the signal day
        LocalDate signalDate,
        LocalDate entryDate,
        BigDecimal entryPrice,
        BigDecimal initialStop,
        boolean trimmed,
        LocalDate exitDate,
        ExitReason exitReason,
        BigDecimal resultR
) {
    public boolean isWin() {
        return resultR.compareTo(BigDecimal.ZERO) > 0;
    }
}