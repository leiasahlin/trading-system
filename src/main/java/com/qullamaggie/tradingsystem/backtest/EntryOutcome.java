package com.qullamaggie.tradingsystem.backtest;

/** Why a signal did or didn't turn into a simulated trade. */
public enum EntryOutcome {
    FILLED,
    STOP_TOO_WIDE,    // over the ADR already at the planned price, rejected live too
    MISSED_BREAKOUT,  // over the ADR, but the price did break out the next day
    NOT_REACHED,      // the price never reached the breakout level
    GAP_TOO_WIDE,     // opened so high that the stop ended up over the ADR
    NO_NEXT_DAY,      // signal on the last day of the data
    TRADE_OPEN        // a trade in the same stock was already open
}

