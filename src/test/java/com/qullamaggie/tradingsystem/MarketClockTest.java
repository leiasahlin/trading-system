package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.data.MarketClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class MarketClockTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2);

    /** A clock frozen at the given New York date and time. */
    private MarketClock clockAtNewYork(LocalDateTime newYorkTime) {
        return new MarketClock(Clock.fixed(newYorkTime.atZone(NEW_YORK).toInstant(), NEW_YORK));
    }

    @Test
    void yesterdaysBarIsCompleteEvenDuringTradingHours() {
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(10, 0));

        assertTrue(clock.isCompleted(WEDNESDAY.minusDays(1)));
    }

    @Test
    void todaysBarIsNotCompleteWhileMarketIsOpen() {
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(10, 0));

        assertFalse(clock.isCompleted(WEDNESDAY));
    }

    @Test
    void todaysBarIsNotCompleteRightAfterClose() {
        // Closed at 16:00, but the provider may not have the final close yet
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(16, 15));

        assertFalse(clock.isCompleted(WEDNESDAY));
    }

    @Test
    void todaysBarIsCompleteAtExactly1630() {
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(16, 30));

        assertTrue(clock.isCompleted(WEDNESDAY));
    }

    @Test
    void todaysBarIsCompleteAtEveningRun() {
        // The evening run starts 17:00 New York time
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(17, 0));

        assertTrue(clock.isCompleted(WEDNESDAY));
    }

    @Test
    void futureBarIsNeverComplete() {
        MarketClock clock = clockAtNewYork(WEDNESDAY.atTime(17, 0));

        assertFalse(clock.isCompleted(WEDNESDAY.plusDays(1)));
    }

    @Test
    void shouldUseNewYorkDateNotStockholmDate() {
        // 00:30 Thursday in Stockholm is still 18:30 Wednesday in New York.
        // Wednesday's bar is complete, and there is no Thursday bar yet.
        LocalDateTime stockholm = WEDNESDAY.plusDays(1).atTime(0, 30);
        MarketClock clock = new MarketClock(
                Clock.fixed(stockholm.atZone(STOCKHOLM).toInstant(), STOCKHOLM));

        assertTrue(clock.isCompleted(WEDNESDAY));
        assertFalse(clock.isCompleted(WEDNESDAY.plusDays(1)));
    }

    @Test
    void shouldUseNewYorkTimeWhenStockholmIsAlreadyEvening() {
        // 22:15 in Stockholm is 16:15 in New York: closed, but not yet final
        LocalDateTime stockholm = WEDNESDAY.atTime(22, 15);
        MarketClock clock = new MarketClock(
                Clock.fixed(stockholm.atZone(STOCKHOLM).toInstant(), STOCKHOLM));

        assertFalse(clock.isCompleted(WEDNESDAY));
    }
}