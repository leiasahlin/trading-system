package com.qullamaggie.tradingsystem.data.service;

import com.qullamaggie.tradingsystem.data.MarketClock;
import com.qullamaggie.tradingsystem.data.MarketDataConfig;
import com.qullamaggie.tradingsystem.data.dto.RefreshSummary;
import com.qullamaggie.tradingsystem.data.dto.StockSplit;
import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.Stock;
import com.qullamaggie.tradingsystem.data.entity.StockType;
import com.qullamaggie.tradingsystem.data.provider.MarketDataProvider;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.data.repository.StockRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class MarketDataService {
    private final MarketDataProvider marketDataProvider;
    private final StockRepository stockRepository;
    private final DailyPriceRepository dailyPriceRepository;
    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);
    private final SplitAdjuster splitAdjuster;
    private final MarketDataConfig config;
    private final PriceHistoryWriter priceHistoryWriter;
    private final MarketClock marketClock;

    private static final int MAX_REFRESH_FAILURES = 3;
    private static final double RESCALE_TOLERANCE = 0.02;
    private static final int MAX_DAYS_WITHOUT_PRICE = 10;


    public MarketDataService(MarketDataProvider marketDataProvider,
                             StockRepository stockRepository,
                             DailyPriceRepository dailyPriceRepository, SplitAdjuster splitAdjuster, MarketDataConfig config, PriceHistoryWriter priceHistoryWriter, MarketClock marketClock) {
        this.marketDataProvider = marketDataProvider;
        this.stockRepository = stockRepository;
        this.dailyPriceRepository = dailyPriceRepository;
        this.splitAdjuster = splitAdjuster;
        this.config = config;
        this.priceHistoryWriter = priceHistoryWriter;
        this.marketClock = marketClock;
    }

    /**
     * Refreshes price data for all tracked stocks.
     * Only fetches missing days since the last stored date.
     */
    public RefreshSummary refreshAllStocks() {
        int sum = 0;
        List<Stock> stocks = stockRepository.findByActiveTrue();

        int processed = 0;
        for (Stock stock : stocks) {
            try {
                int added = refreshPrices(stock);
                sum += added;
                if (added == 0 && hasGoneStale(stock)) {
                    stock.setActive(false);
                    stock.setEligible(false);
                    stockRepository.save(stock);
                    log.warn("{} markerad som inaktiv: inga nya priser på över {} dagar",
                            stock.getSymbol(), MAX_DAYS_WITHOUT_PRICE);
                }
            } catch (HttpClientErrorException e) {
                if (isUnknownSymbol(e)) {
                    registerRefreshFailure(stock);
                } else {
                    log.warn("Kunde inte uppdatera priser för {}: {}", stock.getSymbol(), e.getMessage());
                }
            } catch (Exception e) {
                log.warn("Kunde inte uppdatera priser för {}: {}", stock.getSymbol(), e.getMessage());
            }
            if (++processed % 50 == 0) {
                log.info("Prisuppdatering: {}/{}", processed, stocks.size());
            }
        }
        return new RefreshSummary(stocks.size(), sum);
    }

    /** True if the newest stored bar is too old for the stock to still be trading. */
    private boolean hasGoneStale(Stock stock) {
        if (stock.getType() == StockType.INDEX) {
            return false;   // SPY styr marknadsläget och får aldrig stängas av
        }
        LocalDate limit = LocalDate.now().minusDays(MAX_DAYS_WITHOUT_PRICE);
        return dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock)
                .map(latest -> latest.getDate().isBefore(limit))
                .orElse(false);
    }

    /**
     * Twelve Data answers 400, 404 or 422 when it doesn't recognise the symbol.
     * Other errors (429 rate limit, 5xx) mean the call failed, not that the stock is gone.
     */
    private boolean isUnknownSymbol(HttpClientErrorException e) {
        int status = e.getStatusCode().value();
        return status == 400 || status == 404 || status == 422;
    }

    /**
     * Re-fetches the full history for every stock, including inactive ones and
     * indexes. Meant to be run once after history-start is moved back.
     * A stock that fails keeps its old history.
     */
    public RefreshSummary reseedAllStocks() {
        List<Stock> stocks = stockRepository.findAll();
        int sum = 0;
        int processed = 0;

        for (Stock stock : stocks) {
            try {
                sum += reseedHistory(stock);
            } catch (Exception e) {
                log.warn("Kunde inte hämta om historik för {}: {}", stock.getSymbol(), e.getMessage());
            }
            if (++processed % 50 == 0) {
                log.info("Omhämtning av historik: {}/{}", processed, stocks.size());
            }
        }
        return new RefreshSummary(stocks.size(), sum);
    }

    /**
     * Counts consecutive "unknown symbol" answers. After MAX_REFRESH_FAILURES
     * in a row the stock is deactivated so it is no longer fetched or traded.
     */
    private void registerRefreshFailure(Stock stock) {
        int failures = stock.getRefreshFailures() + 1;
        stock.setRefreshFailures(failures);

        if (failures >= MAX_REFRESH_FAILURES) {
            stock.setActive(false);
            stock.setEligible(false);
            log.warn("{} markerad som inaktiv efter {} försök där symbolen inte hittades",
                    stock.getSymbol(), failures);
        } else {
            log.warn("Symbolen {} hittades inte ({} av {})",
                    stock.getSymbol(), failures, MAX_REFRESH_FAILURES);
        }
        stockRepository.save(stock);
    }

    /**
     * Refreshes price data for a single stock.
     * fetches only the days missing sine the last stored date.
     * If no data exists for the stock, fetches history from 2019 and forward.
     * to ensure sufficient data for indicator calculations (MA, ADR, prior move).
     *
     * @param stock the stock to refresh
     */
    public int refreshPrices(Stock stock) {
        Optional<DailyPrice> latestRow = dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock);

        // New stock: fetch the whole history in one go
        if (latestRow.isEmpty()) {
            List<DailyPrice> history = splitAdjuster.trimBeforeUnexplainedJump(fetchFullHistory(stock));
            dailyPriceRepository.saveAll(history);
            return history.size();
        }

        LocalDate lastStored = latestRow.get().getDate();
        LocalDate startDate = latestRow.get().getDate().plusDays(1);
        LocalDate today = LocalDate.now();

        if (!lastStored.isBefore(today)) {
            return 0;
        }

        long daysToFetch = ChronoUnit.DAYS.between(lastStored, today) + 1;

        List<DailyPrice> prices = marketDataProvider.fetchDailyPrices(stock.getSymbol(), (int) daysToFetch);
        List<DailyPrice> newPrices = new ArrayList<>();

        for (DailyPrice price : prices) {
            if (!price.getDate().isBefore(startDate) && marketClock.isCompleted(price.getDate())) {
                price.setStock(stock);
                newPrices.add(price);
            }
        }

        if (newPrices.isEmpty()) {
            return 0;
        }
        newPrices.sort(Comparator.comparing(DailyPrice::getDate));


        List<DailyPrice> recent = new ArrayList<>();
        recent.add(latestRow.get());
        recent.addAll(newPrices);

        if (historyWasRescaled(latestRow.get(), prices) || splitAdjuster.looksLikeSplit(recent)) {
            log.info("{}: möjlig split, hämtar om historiken", stock.getSymbol());
            return reseedHistory(stock);
        }

        dailyPriceRepository.saveAll(newPrices);
        return newPrices.size();
    }

    /**
     * Fetches all prices from history-start up to today, split-adjusted and
     * sorted oldest first. Nothing is saved.
     */
    private List<DailyPrice> fetchFullHistory(Stock stock) {
        LocalDate startDate = config.historyStart();
        long daysToFetch = ChronoUnit.DAYS.between(startDate, LocalDate.now());

        List<DailyPrice> prices = marketDataProvider.fetchDailyPrices(stock.getSymbol(), (int) daysToFetch);
        List<DailyPrice> history = new ArrayList<>();

        for (DailyPrice price : prices) {
            if (!price.getDate().isBefore(startDate) && marketClock.isCompleted(price.getDate())) {
                price.setStock(stock);
                history.add(price);
            }
        }

        history.sort(Comparator.comparing(DailyPrice::getDate));
        adjustForSplits(stock, history);
        return history;
    }

    /**
     * Replaces the stored history with a fresh fetch from history-start.
     * The old history is kept if the new one is empty or shorter.
     *
     * @return number of rows saved, or 0 if the old history was kept
     */
    public int reseedHistory(Stock stock) {
        List<DailyPrice> history = fetchFullHistory(stock);
        long existing = dailyPriceRepository.countByStock(stock);

        if (history.size() < existing) {
            log.warn("{}: ny historik ({} rader) är kortare än sparad ({}), behåller den gamla",
                    stock.getSymbol(), history.size(), existing);
            return 0;
        }

        List<DailyPrice> usable = splitAdjuster.trimBeforeUnexplainedJump(history);
        if (usable.size() < history.size()) {
            log.warn("{}: klippte bort {} dagar före ett oförklarat hopp",
                    stock.getSymbol(), history.size() - usable.size());
        }

        int deleted = priceHistoryWriter.replaceHistory(stock, usable);
        log.info("{}: ersatte {} rader med {}", stock.getSymbol(), deleted, usable.size());
        return usable.size();
    }

    private void adjustForSplits(Stock stock, List<DailyPrice> prices) {
        if (!splitAdjuster.looksLikeSplit(prices)) {
            return;
        }
        // Twelve Data har oftast redan justerat, så bara splittar
        // som fortfarande syns som ett hopp tas med
        List<StockSplit> splits = marketDataProvider.fetchSplits(stock.getSymbol()).stream()
                .map(split -> splitAdjuster.findRawSplit(prices, split))
                .flatMap(Optional::stream)
                .toList();

        if (!splits.isEmpty()) {
            log.info("{}: justerar historik för {} split(ar)", stock.getSymbol(), splits.size());
            splitAdjuster.adjust(prices, splits);
        }
    }

    /**
     * True if the provider now reports another close for the last stored day,
     * i.e. the history has been rescaled after a split.
     */
    private boolean historyWasRescaled(DailyPrice lastStored, List<DailyPrice> fetched) {
        for (DailyPrice price : fetched) {
            if (price.getDate().equals(lastStored.getDate())) {
                double factor = price.getClose().doubleValue()
                        / lastStored.getClose().doubleValue();
                return Math.abs(factor - 1) > RESCALE_TOLERANCE;
            }
        }
        return false;
    }
}
