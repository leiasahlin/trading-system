package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.EntryOutcome;
import com.qullamaggie.tradingsystem.backtest.TradeSimulator;
import com.qullamaggie.tradingsystem.backtest.TradeSimulator.TradeEntry;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.Indicator;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.indicators.service.IndicatorService;
import com.qullamaggie.tradingsystem.portfolio.PositionCalculator;
import com.qullamaggie.tradingsystem.portfolio.SellRuleConfig;
import com.qullamaggie.tradingsystem.portfolio.SellRuleEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class TradeSimulatorEntryTest {

    private static final LocalDate START = LocalDate.of(2021, 3, 1);

    @Mock private IndicatorService indicatorService;

    private TradeSimulator simulator;
    private List<DailyPrice> prices;

    @BeforeEach
    void setUp() {
        simulator = new TradeSimulator(indicatorService,
                new SellRuleEvaluator(new SellRuleConfig(BigDecimal.valueOf(2), 3, 5, 10)),
                new PositionCalculator(), new IndicatorCalculator(),
                new SellRuleConfig(BigDecimal.valueOf(2), 3, 5, 10));

        // Signal on day 0: low 96. Breakout level (consolidation high) 100, ADR 6 %.
        prices = new ArrayList<>();
        prices.add(bar(0, 98, 99, 96, 98.5));
    }

    @Test
    void shouldNotEnterWhenSignalIsTheLastDay() {
        Optional<TradeEntry> entry = simulator.findEntry(prices, 0);

        assertTrue(entry.isEmpty());
        verifyNoInteractions(indicatorService);
    }

    @Test
    void rejectionReason_breakoutMissedBecauseOfTheStop() {
        givenSignal(100, 3);                      // 4 % risk mot ADR 3 %
        prices.add(bar(1, 99, 103, 98.5, 102));   // men kursen bröt upp
        assertEquals(EntryOutcome.MISSED_BREAKOUT, simulator.rejectionReason(prices, 0));
    }

    @Test
    void shouldNotEnterWhenPriceNeverReachesTheLevel() {
        givenSignal(100, 6);
        prices.add(bar(1, 98.6, 99.9, 98, 99));   // high 99.9 < 100

        assertTrue(simulator.findEntry(prices, 0).isEmpty());
    }

    @Test
    void shouldNotEnterWithoutBreakoutLevel() {
        Indicator noFlag = new Indicator();
        noFlag.setAdr20(BigDecimal.valueOf(6));
        when(indicatorService.calculateIndicators(anyList())).thenReturn(noFlag);
        prices.add(bar(1, 99, 105, 98, 104));

        assertTrue(simulator.findEntry(prices, 0).isEmpty());
    }

    @Test
    void shouldFillAtTheLevelWhenOpeningBelowIt() {
        givenSignal(100, 6);
        prices.add(bar(1, 99, 103, 98.5, 102));

        TradeEntry entry = simulator.findEntry(prices, 0).orElseThrow();

        assertEquals(1, entry.entryIndex());
        assertEquals(0, BigDecimal.valueOf(100).compareTo(entry.entryPrice()));
        // The stop is the signal day's low, not the consolidation low
        assertEquals(0, BigDecimal.valueOf(96).compareTo(entry.stop()));
    }

    @Test
    void shouldFillAtTheOpenWhenGappingAboveTheLevel() {
        givenSignal(100, 6);
        prices.add(bar(1, 101, 104, 100.5, 103));   // opens above 100

        TradeEntry entry = simulator.findEntry(prices, 0).orElseThrow();

        assertEquals(0, BigDecimal.valueOf(101).compareTo(entry.entryPrice()));
    }

    @Test
    void shouldRejectWhenStopIsFurtherAwayThanAdr() {
        givenSignal(100, 3);                         // risk (100-96)/100 = 4 % > ADR 3 %
        prices.add(bar(1, 99, 103, 98.5, 102));

        assertTrue(simulator.findEntry(prices, 0).isEmpty());
    }

    @Test
    void shouldAcceptWhenStopIsExactlyAdrAway() {
        givenSignal(100, 4);                         // risk exactly 4 % = ADR
        prices.add(bar(1, 99, 103, 98.5, 102));

        assertTrue(simulator.findEntry(prices, 0).isPresent());
    }

    @Test
    void adrRuleShouldUseTheActualFillAfterAGap() {
        // At the level the risk is 4 % (OK with ADR 5 %), but the gap fill at 102
        // makes it (102-96)/102 = 5.9 %, which is more than the ADR
        givenSignal(100, 5);
        prices.add(bar(1, 102, 106, 101, 105));

        assertTrue(simulator.findEntry(prices, 0).isEmpty());
    }

    @Test
    void indicatorsShouldOnlySeePricesUpToTheSignalDay() {
        givenSignal(100, 6);
        prices.add(bar(1, 99, 103, 98.5, 102));
        prices.add(bar(2, 102, 110, 101, 109));

        simulator.findEntry(prices, 0);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DailyPrice>> captor = ArgumentCaptor.forClass(List.class);
        verify(indicatorService).calculateIndicators(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(START, captor.getValue().getLast().getDate());
    }

    @Test
    void rejectionReason_stopTooWideAtPlannedPrice() {
        givenSignal(100, 3);                         // 4 % risk mot ADR 3 %
        prices.add(bar(1, 98.6, 99.9, 98, 99));      // nådde inte heller nivån
        assertEquals(EntryOutcome.STOP_TOO_WIDE, simulator.rejectionReason(prices, 0));
    }

    @Test
    void rejectionReason_levelNotReached() {
        givenSignal(100, 6);
        prices.add(bar(1, 98.6, 99.9, 98, 99));
        assertEquals(EntryOutcome.NOT_REACHED, simulator.rejectionReason(prices, 0));
    }

    @Test
    void rejectionReason_gapMadeTheStopTooWide() {
        givenSignal(100, 5);                         // 4 % vid nivån, 5,9 % vid öppningen
        prices.add(bar(1, 102, 106, 101, 105));
        assertEquals(EntryOutcome.GAP_TOO_WIDE, simulator.rejectionReason(prices, 0));
    }

    @Test
    void rejectionReason_signalOnTheLastDay() {
        assertEquals(EntryOutcome.NO_NEXT_DAY, simulator.rejectionReason(prices, 0));
    }

    private void givenSignal(double consolidationHigh, double adr) {
        Indicator indicator = new Indicator();
        indicator.setConsolidationHigh(BigDecimal.valueOf(consolidationHigh));
        indicator.setAdr20(BigDecimal.valueOf(adr));
        when(indicatorService.calculateIndicators(anyList())).thenReturn(indicator);
    }

    private DailyPrice bar(int day, double open, double high, double low, double close) {
        DailyPrice p = new DailyPrice();
        p.setDate(START.plusDays(day));
        p.setOpen(BigDecimal.valueOf(open));
        p.setHigh(BigDecimal.valueOf(high));
        p.setLow(BigDecimal.valueOf(low));
        p.setClose(BigDecimal.valueOf(close));
        return p;
    }
}