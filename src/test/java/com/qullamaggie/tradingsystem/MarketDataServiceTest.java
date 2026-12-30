package com.qullamaggie.tradingsystem;

import com.qullamaggie.tradingsystem.data.MarketClock;
import com.qullamaggie.tradingsystem.data.MarketDataConfig;
import com.qullamaggie.tradingsystem.data.dto.RefreshSummary;
import com.qullamaggie.tradingsystem.data.dto.StockSplit;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.Stock;
import com.qullamaggie.tradingsystem.data.provider.MarketDataProvider;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.data.repository.StockRepository;
import com.qullamaggie.tradingsystem.data.service.MarketDataService;
import com.qullamaggie.tradingsystem.data.service.PriceHistoryWriter;
import com.qullamaggie.tradingsystem.data.service.SplitAdjuster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class MarketDataServiceTest {

    @Mock private MarketDataProvider marketDataProvider;
    @Mock private StockRepository stockRepository;
    @Mock private DailyPriceRepository dailyPriceRepository;
    @Mock private PriceHistoryWriter priceHistoryWriter;

    private MarketDataService marketDataService;
    private Stock stock;

    @BeforeEach
    void setUp() {
        marketDataService = new MarketDataService(
                marketDataProvider, stockRepository, dailyPriceRepository, new SplitAdjuster(),
                new MarketDataConfig(LocalDate.of(2019, 12, 1)),
                priceHistoryWriter, new MarketClock());

        stock = new Stock();
        stock.setSymbol("AAPL");
    }

    @Test
    public void refreshShouldReseedWhenHistoryWasRescaled() {
        // 3:2-split: 90 hos oss, 60 hos leverantören för samma dag
        stubRefresh("90", "60", "61");

        assertEquals(2, marketDataService.refreshPrices(stock));

        verify(priceHistoryWriter).replaceHistory(eq(stock), anyList());
        verify(dailyPriceRepository, never()).saveAll(anyList());
    }

    @Test
    public void reseedShouldDropHistoryBeforeUnexplainedJump() {
        // LIFE: tickern bytte bolag i januari 2026
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(List.of(
                fullPrice(LocalDate.of(2026, 1, 27), "0.67"),
                fullPrice(LocalDate.of(2026, 1, 28), "0.6742"),
                fullPrice(LocalDate.of(2026, 1, 29), "16.85"),
                fullPrice(LocalDate.of(2026, 1, 30), "17.00")));
        when(dailyPriceRepository.countByStock(stock)).thenReturn(4L);

        assertEquals(2, marketDataService.reseedHistory(stock));

        verify(priceHistoryWriter).replaceHistory(eq(stock), argThat(list ->
                list.getFirst().getDate().equals(LocalDate.of(2026, 1, 29))));
    }

    @Test
    public void refreshShouldReseedWhenNewPriceIsRawAfterSplit() {
        stubRefresh("499.23", "499.23", "129.04");
        when(marketDataProvider.fetchSplits("AAPL")).thenReturn(List.of(
                new StockSplit(LocalDate.now().minusDays(2), new BigDecimal("0.25"))));

        marketDataService.refreshPrices(stock);

        verify(priceHistoryWriter).replaceHistory(eq(stock), argThat(list ->
                list.getFirst().getClose().compareTo(new BigDecimal("124.8075")) == 0));
    }

    @Test
    public void refreshShouldOnlySaveNewDaysWithoutSplit() {
        stubRefresh("60", "60", "61");

        assertEquals(1, marketDataService.refreshPrices(stock));

        verify(dailyPriceRepository).saveAll(anyList());
        verify(priceHistoryWriter, never()).replaceHistory(any(), anyList());
    }

    /** Sparad kurs, leverantörens kurs för samma dag och kursen dagen efter. */
    private void stubRefresh(String stored, String sameDay, String nextDay) {
        LocalDate lastDay = LocalDate.now().minusDays(3);
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(fullPrice(lastDay, stored)));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(List.of(
                fullPrice(lastDay.plusDays(1), nextDay),
                fullPrice(lastDay, sameDay)));
    }

    @Test
    public void refreshShouldReseedAfterReverseSplit() {
        // Omvänd split 1:10: 5 hos oss, 50 hos leverantören för samma dag
        stubRefresh("5", "50", "51");

        assertEquals(2, marketDataService.refreshPrices(stock));

        verify(priceHistoryWriter).replaceHistory(eq(stock), anyList());
    }

    @Test
    public void shouldFetchFromHistoryStartForNewStock() {
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.empty());

        DailyPrice fakePrice = new DailyPrice();
        fakePrice.setDate(LocalDate.now().minusDays(1));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(fakePrice));

        marketDataService.refreshPrices(stock);

        // The number of days asked for must reach all the way back to history-start
        int expectedDays = (int) ChronoUnit.DAYS.between(LocalDate.of(2019, 12, 1), LocalDate.now());
        verify(marketDataProvider).fetchDailyPrices("AAPL", expectedDays);
        verify(dailyPriceRepository).saveAll(anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldFetchTodaysBarWhenYesterdayIsStored() {
        ZoneId newYork = ZoneId.of("America/New_York");
        LocalDate today = LocalDate.now();
        MarketClock afterClose = new MarketClock(
                Clock.fixed(today.atTime(17, 0).atZone(newYork).toInstant(), newYork));
        MarketDataService service = new MarketDataService(
                marketDataProvider, stockRepository, dailyPriceRepository, new SplitAdjuster(),
                new MarketDataConfig(LocalDate.of(2019, 12, 1)), priceHistoryWriter, afterClose);

        DailyPrice yesterdayBar = priceOn(today.minusDays(1));
        DailyPrice todayBar = priceOn(today);
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(yesterdayBar));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(todayBar, yesterdayBar));

        assertEquals(1, service.refreshPrices(stock));

        verify(marketDataProvider).fetchDailyPrices("AAPL", 2);
        ArgumentCaptor<List<DailyPrice>> saved = ArgumentCaptor.forClass(List.class);
        verify(dailyPriceRepository).saveAll(saved.capture());
        assertEquals(List.of(todayBar), saved.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldDropPricesBeforeHistoryStart() {
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.empty());

        DailyPrice tooOld = new DailyPrice();
        tooOld.setDate(LocalDate.of(2019, 11, 29));
        tooOld.setClose(BigDecimal.TEN);
        DailyPrice onStart = new DailyPrice();
        onStart.setDate(LocalDate.of(2019, 12, 2));
        onStart.setClose(BigDecimal.TEN);
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(tooOld, onStart));

        marketDataService.refreshPrices(stock);

        ArgumentCaptor<List<DailyPrice>> saved = ArgumentCaptor.forClass(List.class);
        verify(dailyPriceRepository).saveAll(saved.capture());
        assertEquals(List.of(onStart), saved.getValue());
    }

    @Test
    public void shouldFetchOnlyMissingDaysForExistingStock() {
        // Pretend the latest date in database is 3 days ago
        DailyPrice existingPrice = new DailyPrice();
        existingPrice.setDate(LocalDate.now().minusDays(3));
        existingPrice.setClose(new BigDecimal("100"));
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(existingPrice));

        //Pretend the provider returns data
        DailyPrice fakePrice = new DailyPrice();
        fakePrice.setDate(LocalDate.now().minusDays(2));
        fakePrice.setClose(new BigDecimal("101"));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(fakePrice));

        marketDataService.refreshPrices(stock);

        verify(marketDataProvider).fetchDailyPrices(eq("AAPL"), eq(4));
        verify(dailyPriceRepository).saveAll(anyList());
    }

    @Test
    public void shouldDoNothingWhenDataIsUpToDate() {
        // Låtsas att senaste datum är idag
        DailyPrice existingPrice = new DailyPrice();
        existingPrice.setDate(LocalDate.now());
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(existingPrice));

        marketDataService.refreshPrices(stock);

        // Verifiera att varken providern eller saveAll anropades
        verify(marketDataProvider, never()).fetchDailyPrices(any(), anyInt());
        verify(dailyPriceRepository, never()).saveAll(anyList());
    }

    @Test
    public void shouldHandleNoNewPricesOnMarketHoliday() {
        // Last stored day is yesterday, but the market was closed today
        DailyPrice existingPrice = new DailyPrice();
        existingPrice.setDate(LocalDate.now().minusDays(2));
        existingPrice.setClose(new BigDecimal("100"));
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(existingPrice));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of());

        int saved = marketDataService.refreshPrices(stock);

        assertEquals(0, saved);
        // No split check without a new day to compare against
        verify(marketDataProvider, never()).fetchSplits(any());
    }

    @Test
    public void reseedShouldReplaceHistoryWhenNewIsLonger() {
        List<DailyPrice> fetched = pricesFrom(LocalDate.of(2019, 12, 2), 1750);
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(fetched);
        when(dailyPriceRepository.countByStock(stock)).thenReturn(250L);
        when(priceHistoryWriter.replaceHistory(eq(stock), anyList())).thenReturn(250);

        int saved = marketDataService.reseedHistory(stock);

        assertEquals(1750, saved);
        verify(priceHistoryWriter).replaceHistory(eq(stock), argThat(list -> list.size() == 1750));
    }

    @Test
    public void reseedShouldKeepOldHistoryWhenNewIsShorter() {
        List<DailyPrice> fetched = pricesFrom(LocalDate.now().minusDays(30), 30);
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(fetched);
        when(dailyPriceRepository.countByStock(stock)).thenReturn(250L);

        int saved = marketDataService.reseedHistory(stock);

        assertEquals(0, saved);
        verify(priceHistoryWriter, never()).replaceHistory(any(), anyList());
    }

    @Test
    public void reseedShouldKeepOldHistoryWhenFetchReturnsNothing() {
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(List.of());
        when(dailyPriceRepository.countByStock(stock)).thenReturn(250L);

        int saved = marketDataService.reseedHistory(stock);

        assertEquals(0, saved);
        verify(priceHistoryWriter, never()).replaceHistory(any(), anyList());
    }

    /** Builds consecutive daily prices, oldest first, with a flat close of 10. */
    private List<DailyPrice> pricesFrom(LocalDate start, int count) {
        List<DailyPrice> prices = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            DailyPrice p = new DailyPrice();
            p.setDate(start.plusDays(i));
            p.setClose(BigDecimal.TEN);
            prices.add(p);
        }
        return prices;
    }

    @Test
    public void reseedAllShouldContinueWhenOneStockFails() {
        Stock broken = new Stock();
        broken.setSymbol("GONE");
        when(stockRepository.findAll()).thenReturn(List.of(broken, stock));

        // GONE is delisted and Twelve Data answers 404
        when(marketDataProvider.fetchDailyPrices(eq("GONE"), anyInt()))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, null, null));

        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(pricesFrom(LocalDate.of(2019, 12, 2), 1750));
        when(dailyPriceRepository.countByStock(stock)).thenReturn(250L);

        RefreshSummary summary = marketDataService.reseedAllStocks();

        assertEquals(2, summary.stocksProcessed());
        assertEquals(1750, summary.rowsFetched());
        // The failing stock never reaches the writer, so its old history stays
        verify(priceHistoryWriter, never()).replaceHistory(eq(broken), anyList());
        verify(priceHistoryWriter).replaceHistory(eq(stock), anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldNotSaveTodaysBarWhileMarketIsOpen() {
        ZoneId newYork = ZoneId.of("America/New_York");
        LocalDate todayNy = LocalDate.now(newYork);

        // Frozen at 10:00 New York time today: the market is open
        MarketClock openMarket = new MarketClock(
                Clock.fixed(todayNy.atTime(10, 0).atZone(newYork).toInstant(), newYork));
        MarketDataService service = new MarketDataService(
                marketDataProvider, stockRepository, dailyPriceRepository, new SplitAdjuster(),
                new MarketDataConfig(LocalDate.of(2019, 6, 1)), priceHistoryWriter, openMarket);

        DailyPrice lastStored = new DailyPrice();
        lastStored.setDate(todayNy.minusDays(3));
        lastStored.setClose(BigDecimal.TEN);
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(lastStored));

        DailyPrice twoDaysAgo = priceOn(todayNy.minusDays(2));
        DailyPrice yesterday = priceOn(todayNy.minusDays(1));
        DailyPrice today = priceOn(todayNy);   // half a day of trading
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(twoDaysAgo, yesterday, today));

        int saved = service.refreshPrices(stock);

        ArgumentCaptor<List<DailyPrice>> captor = ArgumentCaptor.forClass(List.class);
        verify(dailyPriceRepository).saveAll(captor.capture());
        assertEquals(List.of(twoDaysAgo, yesterday), captor.getValue());
        assertEquals(2, saved);
    }

    private DailyPrice priceOn(LocalDate date) {
        DailyPrice p = new DailyPrice();
        p.setDate(date);
        p.setClose(BigDecimal.TEN);
        return p;
    }

    @Test
    public void reseedShouldNotAdjustSplitTwice() {
        // Splitten är redan justerad. Hoppet 130 -> 300 är en påhittad
        // kursrörelse som får looksLikeSplit att reagera
        assertFirstCloseAfterReseed("124.8075", List.of(
                fullPrice(LocalDate.of(2020, 8, 28), "124.8075"),
                fullPrice(LocalDate.of(2020, 8, 31), "129.04"),
                fullPrice(LocalDate.of(2021, 1, 4), "130"),
                fullPrice(LocalDate.of(2021, 1, 5), "300")));
    }

    @Test
    public void reseedShouldAdjustRawSplit() {
        assertFirstCloseAfterReseed("124.8075", List.of(
                fullPrice(LocalDate.of(2020, 8, 28), "499.23"),
                fullPrice(LocalDate.of(2020, 8, 31), "129.04")));
    }

    @SuppressWarnings("unchecked")
    private void assertFirstCloseAfterReseed(String expected, List<DailyPrice> fetched) {
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt())).thenReturn(fetched);
        when(marketDataProvider.fetchSplits("AAPL")).thenReturn(List.of(
                new StockSplit(LocalDate.of(2020, 8, 31), new BigDecimal("0.25"))));

        marketDataService.reseedHistory(stock);

        ArgumentCaptor<List<DailyPrice>> saved = ArgumentCaptor.forClass(List.class);
        verify(priceHistoryWriter).replaceHistory(eq(stock), saved.capture());
        assertEquals(0, new BigDecimal(expected).compareTo(saved.getValue().getFirst().getClose()));
    }

    private DailyPrice fullPrice(LocalDate date, String close) {
        DailyPrice p = new DailyPrice();
        p.setDate(date);
        p.setOpen(new BigDecimal(close));
        p.setHigh(new BigDecimal(close));
        p.setLow(new BigDecimal(close));
        p.setClose(new BigDecimal(close));
        p.setVolume(1_000_000L);
        return p;
    }

    @Test
    public void refreshAllShouldDeactivateStockWithoutNewPrices() {
        refreshAllWithLatestPriceFrom(LocalDate.now().minusDays(30));
        assertFalse(stock.isActive());
    }

    @Test
    public void refreshAllShouldKeepStockActiveOverALongWeekend() {
        refreshAllWithLatestPriceFrom(LocalDate.now().minusDays(4));
        assertTrue(stock.isActive());
    }

    private void refreshAllWithLatestPriceFrom(LocalDate date) {
        DailyPrice latest = fullPrice(date, "10");
        when(stockRepository.findByActiveTrue()).thenReturn(List.of(stock));
        when(dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock))
                .thenReturn(Optional.of(latest));
        when(marketDataProvider.fetchDailyPrices(eq("AAPL"), anyInt()))
                .thenReturn(List.of(latest));

        marketDataService.refreshAllStocks();
    }
}
