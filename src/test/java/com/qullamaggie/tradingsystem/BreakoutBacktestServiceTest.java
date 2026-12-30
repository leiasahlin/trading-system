package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.backtest.*;
import com.qullamaggie.tradingsystem.backtest.TradeSimulator.TradeEntry;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import com.qullamaggie.tradingsystem.data.entity.Stock;
import com.qullamaggie.tradingsystem.data.entity.StockType;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.data.repository.StockRepository;
import com.qullamaggie.tradingsystem.market.MarketRegimeConfig;
import com.qullamaggie.tradingsystem.market.RegimeMode;
import com.qullamaggie.tradingsystem.scanner.BreakoutCriterion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class BreakoutBacktestServiceTest {

    private static final LocalDate FROM = LocalDate.of(2020, 1, 2);

    @Mock private StockRepository stockRepository;
    @Mock private DailyPriceRepository dailyPriceRepository;
    @Mock private RegimeHistory regimeHistory;
    @Mock private StockHistoryEvaluator stockHistoryEvaluator;
    @Mock private TradeSimulator tradeSimulator;
    @Mock private LeaderHistory leaderHistory;

    private BreakoutBacktestService service;
    private Stock spy;
    private Stock aapl;
    private Stock tsla;

    @BeforeEach
    void setUp() {
        MarketRegimeConfig config = new MarketRegimeConfig(List.of("SPY"), RegimeMode.ANY, 10, 20);
        service = new BreakoutBacktestService(stockRepository, dailyPriceRepository,
                regimeHistory, stockHistoryEvaluator, config, tradeSimulator, leaderHistory);

        spy = stock("SPY", StockType.INDEX);
        aapl = stock("AAPL", StockType.TRADEABLE);
        tsla = stock("TSLA", StockType.TRADEABLE);

        // AAPL och TSLA är ledare alla dagar, om inte testet säger något annat
        Map<LocalDate, Set<String>> leaders = new HashMap<>();
        for (int i = 0; i < 400; i++) {
            leaders.put(FROM.plusDays(i), Set.of("AAPL", "TSLA"));
        }
        lenient().when(leaderHistory.build(anyMap(), any())).thenReturn(leaders);
    }

    @Test
    void signalFromNonLeaderShouldNotBecomeATrade() {
        List<DailyPrice> prices = givenAaplPrices(10);
        givenDays(day(prices, 4, RegimeStatus.RISK_ON, DayStatus.EVALUATED));
        when(leaderHistory.build(anyMap(), any())).thenReturn(Map.of());

        BreakoutStats stats = service.run(FROM);

        assertTrue(stats.trades().isEmpty());
        assertEquals(1, stats.byYear().get(2020).notLeader());
        verifyNoInteractions(tradeSimulator);
    }

    @Test
    void shouldStopWhenIndexIsMissing() {
        when(stockRepository.findBySymbol("SPY")).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> service.run(FROM));
        verifyNoInteractions(stockHistoryEvaluator);
    }

    @Test
    void shouldBuildRegimeFromIndexAndPassItOn() {
        List<DailyPrice> spyPrices = List.of(new DailyPrice());
        Map<LocalDate, RegimeStatus> regimes = Map.of(FROM, RegimeStatus.RISK_ON);
        when(stockRepository.findBySymbol("SPY")).thenReturn(Optional.of(spy));
        when(dailyPriceRepository.findByStockOrderByDateAsc(spy)).thenReturn(spyPrices);
        when(regimeHistory.build("SPY", spyPrices)).thenReturn(regimes);
        when(stockRepository.findAll()).thenReturn(List.of(aapl));
        when(dailyPriceRepository.findByStockOrderByDateAsc(aapl)).thenReturn(List.of());
        when(stockHistoryEvaluator.evaluate(eq("AAPL"), anyList(), eq(regimes), eq(FROM)))
                .thenReturn(List.of());

        service.run(FROM);

        verify(stockHistoryEvaluator).evaluate(eq("AAPL"), anyList(), eq(regimes), eq(FROM));
    }

    @Test
    void shouldSkipIndexAndUseEachStocksOwnSymbol() {
        givenIndexWithRegimes();
        when(stockRepository.findAll()).thenReturn(List.of(spy, aapl, tsla));
        when(dailyPriceRepository.findByStockOrderByDateAsc(aapl)).thenReturn(List.of());
        when(dailyPriceRepository.findByStockOrderByDateAsc(tsla)).thenReturn(List.of());
        when(stockHistoryEvaluator.evaluate(any(), anyList(), anyMap(), any()))
                .thenReturn(List.of());

        service.run(FROM);

        verify(stockHistoryEvaluator).evaluate(eq("AAPL"), anyList(), anyMap(), eq(FROM));
        verify(stockHistoryEvaluator).evaluate(eq("TSLA"), anyList(), anyMap(), eq(FROM));
        verify(stockHistoryEvaluator, never()).evaluate(eq("SPY"), anyList(), anyMap(), any());
    }

    @Test
    void shouldContinueWhenOneStockFails() {
        givenIndexWithRegimes();
        when(stockRepository.findAll()).thenReturn(List.of(aapl, tsla));
        when(dailyPriceRepository.findByStockOrderByDateAsc(aapl)).thenReturn(List.of());
        when(dailyPriceRepository.findByStockOrderByDateAsc(tsla)).thenReturn(List.of());
        when(stockHistoryEvaluator.evaluate(eq("AAPL"), anyList(), anyMap(), any()))
                .thenThrow(new RuntimeException("broken data"));
        BreakoutDay signal = new BreakoutDay("TSLA", LocalDate.of(2021, 1, 4),
                RegimeStatus.RISK_ON, DayStatus.EVALUATED, EnumSet.noneOf(BreakoutCriterion.class));
        when(stockHistoryEvaluator.evaluate(eq("TSLA"), anyList(), anyMap(), any()))
                .thenReturn(List.of(signal));

        BreakoutStats stats = service.run(FROM);

        assertEquals(List.of(signal), stats.interestingDays());
        assertEquals(1, stats.byYear().get(2021).signals());
    }

    // --- simulated trades ---

    @Test
    void shouldSimulateOnlySignalDays() {
        List<DailyPrice> prices = givenAaplPrices(10);
        givenDays(
                day(prices, 2, RegimeStatus.RISK_ON, DayStatus.NO_FLAG),
                day(prices, 3, RegimeStatus.RISK_ON, DayStatus.EVALUATED, BreakoutCriterion.PULLBACK),
                day(prices, 4, RegimeStatus.RISK_ON, DayStatus.EVALUATED));     // the only signal
        givenEveryOrderFilledAndClosedOn(prices, 6);

        BreakoutStats stats = service.run(FROM);

        assertEquals(1, stats.trades().size());
        verify(tradeSimulator).findEntry(prices, 4);
    }

    @Test
    void everySignalShouldGetAnOutcome() {
        List<DailyPrice> prices = givenAaplPrices(10);
        givenDays(
                day(prices, 2, RegimeStatus.RISK_ON, DayStatus.EVALUATED),
                day(prices, 3, RegimeStatus.RISK_ON, DayStatus.EVALUATED),
                day(prices, 5, RegimeStatus.RISK_ON, DayStatus.EVALUATED));
        when(tradeSimulator.findEntry(prices, 2)).thenReturn(Optional.empty());
        when(tradeSimulator.rejectionReason(prices, 2)).thenReturn(EntryOutcome.STOP_TOO_WIDE);
        when(tradeSimulator.findEntry(prices, 3)).thenReturn(Optional.of(entryAt(4)));
        when(tradeSimulator.runTrade(eq("AAPL"), any(), eq(prices), eq(3), any()))
                .thenReturn(trade(prices, 3, 8));

        BreakoutStats stats = service.run(FROM);

        assertEquals(List.of(EntryOutcome.STOP_TOO_WIDE, EntryOutcome.FILLED, EntryOutcome.TRADE_OPEN),
                stats.outcomes().stream().map(SignalOutcome::outcome).toList());
    }

    @Test
    void signalWhileTradeIsOpenShouldBeIgnored_butSignalOnExitDayIsAllowed() {
        List<DailyPrice> prices = givenAaplPrices(20);
        givenDays(
                day(prices, 2, RegimeStatus.RISK_ON, DayStatus.EVALUATED),     // trade, closes on day 6
                day(prices, 4, RegimeStatus.RISK_ON, DayStatus.EVALUATED),     // still open: ignored
                day(prices, 6, RegimeStatus.RISK_ON, DayStatus.EVALUATED));    // exit day: allowed
        givenEveryOrderFilledAndClosedOn(prices, 6);

        BreakoutStats stats = service.run(FROM);

        assertEquals(2, stats.trades().size());
        verify(tradeSimulator).findEntry(prices, 2);
        verify(tradeSimulator, never()).findEntry(prices, 4);
        verify(tradeSimulator).findEntry(prices, 6);
    }

    @Test
    void riskOffTradeShouldNotBlockRiskOnSignal() {
        List<DailyPrice> prices = givenAaplPrices(20);
        givenDays(
                day(prices, 2, RegimeStatus.RISK_OFF, DayStatus.EVALUATED),    // informational trade
                day(prices, 4, RegimeStatus.RISK_ON, DayStatus.EVALUATED));    // must still be bought
        givenEveryOrderFilledAndClosedOn(prices, 10);

        BreakoutStats stats = service.run(FROM);

        assertEquals(2, stats.trades().size());
        verify(tradeSimulator).findEntry(prices, 4);
    }

    @Test
    void unfilledOrderShouldNotBlockTheNextSignal() {
        List<DailyPrice> prices = givenAaplPrices(10);
        givenDays(
                day(prices, 2, RegimeStatus.RISK_ON, DayStatus.EVALUATED),
                day(prices, 3, RegimeStatus.RISK_ON, DayStatus.EVALUATED));
        when(tradeSimulator.findEntry(prices, 2)).thenReturn(Optional.empty());
        when(tradeSimulator.findEntry(prices, 3)).thenReturn(Optional.of(entryAt(4)));
        when(tradeSimulator.runTrade(eq("AAPL"), any(), eq(prices), eq(3), any()))
                .thenReturn(trade(prices, 3, 8));

        BreakoutStats stats = service.run(FROM);

        assertEquals(1, stats.trades().size());
        verify(tradeSimulator, never()).runTrade(any(), any(), any(), eq(2), any());
    }

    @Test
    void shouldSkipDuplicateTickers() {
        givenIndexWithRegimes();
        when(stockRepository.findAll()).thenReturn(List.of(stock("WETF", StockType.DUPLICATE)));

        service.run(FROM);

        verifyNoInteractions(stockHistoryEvaluator);
    }

    private List<DailyPrice> givenAaplPrices(int count) {
        givenIndexWithRegimes();
        when(stockRepository.findAll()).thenReturn(List.of(aapl));
        List<DailyPrice> prices = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            DailyPrice p = new DailyPrice();
            p.setDate(FROM.plusDays(i));
            prices.add(p);
        }
        when(dailyPriceRepository.findByStockOrderByDateAsc(aapl)).thenReturn(prices);
        return prices;
    }

    private void givenDays(BreakoutDay... days) {
        when(stockHistoryEvaluator.evaluate(eq("AAPL"), anyList(), anyMap(), any()))
                .thenReturn(List.of(days));
    }

    /** Every order is filled the day after its signal and closed on exitIndex. */
    private void givenEveryOrderFilledAndClosedOn(List<DailyPrice> prices, int exitIndex) {
        when(tradeSimulator.findEntry(eq(prices), anyInt()))
                .thenAnswer(inv -> Optional.of(entryAt(inv.<Integer>getArgument(1) + 1)));
        when(tradeSimulator.runTrade(eq("AAPL"), any(), eq(prices), anyInt(), any()))
                .thenAnswer(inv -> trade(prices, inv.<Integer>getArgument(3), exitIndex));
    }

    private BreakoutDay day(List<DailyPrice> prices, int index, RegimeStatus regime,
                            DayStatus status, BreakoutCriterion... failed) {
        Set<BreakoutCriterion> failedSet = failed.length == 0
                ? EnumSet.noneOf(BreakoutCriterion.class)
                : EnumSet.copyOf(List.of(failed));
        return new BreakoutDay("AAPL", prices.get(index).getDate(), regime, status, failedSet);
    }

    private TradeEntry entryAt(int index) {
        return new TradeEntry(index, BigDecimal.valueOf(100), BigDecimal.valueOf(96));
    }

    private SimulatedTrade trade(List<DailyPrice> prices, int signalIndex, int exitIndex) {
        return new SimulatedTrade("AAPL", RegimeStatus.RISK_ON,
                prices.get(signalIndex).getDate(), prices.get(signalIndex + 1).getDate(),
                BigDecimal.valueOf(100), BigDecimal.valueOf(96), false,
                prices.get(exitIndex).getDate(), ExitReason.INITIAL_STOP, BigDecimal.valueOf(-1));
    }

    private void givenIndexWithRegimes() {
        when(stockRepository.findBySymbol("SPY")).thenReturn(Optional.of(spy));
        when(dailyPriceRepository.findByStockOrderByDateAsc(spy)).thenReturn(List.of());
        when(regimeHistory.build(eq("SPY"), anyList())).thenReturn(Map.of());
    }

    private Stock stock(String symbol, StockType type) {
        Stock s = new Stock();
        s.setSymbol(symbol);
        s.setType(type);
        return s;
    }
}