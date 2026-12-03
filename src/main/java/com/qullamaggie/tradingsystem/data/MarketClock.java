package com.qullamaggie.tradingsystem.data;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Knows when a daily bar is final. The US market closes 16:00 New York time;
 * the extra half hour gives the data provider time to publish the final close.
 */
@Component
public class MarketClock {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalTime BAR_FINAL_AFTER = LocalTime.of(16, 30);

    private final Clock clock;

    /** Used by Spring: the real system clock. */
    public MarketClock() {
        this(Clock.systemUTC());
    }

    /** Used by tests: a fixed clock. */
    public MarketClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * True if the bar for the given date is complete and safe to store.
     */
    public boolean isCompleted(LocalDate barDate) {
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(NEW_YORK);
        LocalDate today = now.toLocalDate();

        if (barDate.isBefore(today)) {
            return true;
        }
        return barDate.equals(today) && !now.toLocalTime().isBefore(BAR_FINAL_AFTER);
    }
}