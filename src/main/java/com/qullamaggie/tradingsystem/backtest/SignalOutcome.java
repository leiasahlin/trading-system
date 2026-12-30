package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;

import java.time.LocalDate;

/** What happened to one signal. */
public record SignalOutcome(String symbol, LocalDate date, RegimeStatus regime, EntryOutcome outcome) {}
