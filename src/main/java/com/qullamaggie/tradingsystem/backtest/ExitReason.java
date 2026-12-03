package com.qullamaggie.tradingsystem.backtest;

/** How a simulated trade ended. */
public enum ExitReason {
    INITIAL_STOP,     // the initial stop was hit before any trim
    BREAKEVEN_STOP,   // the stop at breakeven was hit after the trim
    MA_EXIT,          // closed below the MA after the trim, sold next open
    OPEN_AT_END       // still open when the data ended, valued at last close
}