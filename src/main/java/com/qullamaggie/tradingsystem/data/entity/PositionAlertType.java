package com.qullamaggie.tradingsystem.data.entity;

public enum PositionAlertType {
    TRIM,
    MOVE_STOP_TO_BREAKEVEN,
    // No longer created: the MA rule is now a close-based exit (Kullamägi).
    // Kept so that old rows in position_alerts can still be read.
    TRAILING_STOP_UPDATE,
    EXIT,
    STOP_BREACH
}
