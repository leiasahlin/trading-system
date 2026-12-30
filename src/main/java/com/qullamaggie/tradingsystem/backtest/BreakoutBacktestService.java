package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import com.qullamaggie.tradingsystem.data.entity.Stock;
import com.qullamaggie.tradingsystem.data.entity.StockType;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.data.repository.StockRepository;
import com.qullamaggie.tradingsystem.market.MarketRegimeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Runs the breakout signal backtest: builds the historical market regime,
 * then judges every stock day by day and collects the results.
 */
@Service
public class BreakoutBacktestService {
    private static final Logger log = LoggerFactory.getLogger(BreakoutBacktestService.class);

    private final StockRepository stockRepository;
    private final DailyPriceRepository dailyPriceRepository;
    private final RegimeHistory regimeHistory;
    private final StockHistoryEvaluator stockHistoryEvaluator;
    private final MarketRegimeConfig regimeConfig;
    private final TradeSimulator tradeSimulator;
    private final LeaderHistory leaderHistory;

    public BreakoutBacktestService(StockRepository stockRepository,
                                   DailyPriceRepository dailyPriceRepository,
                                   RegimeHistory regimeHistory,
                                   StockHistoryEvaluator stockHistoryEvaluator,
                                   MarketRegimeConfig regimeConfig,
                                   TradeSimulator tradeSimulator,
                                   LeaderHistory leaderHistory) {
        this.stockRepository = stockRepository;
        this.dailyPriceRepository = dailyPriceRepository;
        this.regimeHistory = regimeHistory;
        this.stockHistoryEvaluator = stockHistoryEvaluator;
        this.regimeConfig = regimeConfig;
        this.tradeSimulator = tradeSimulator;
        this.leaderHistory = leaderHistory;
    }

    public BreakoutStats run(LocalDate from) {
        Instant started = Instant.now();

        // 1. Market regime per day, from the index
        String indexSymbol = regimeConfig.indexes().getFirst();
        Stock index = stockRepository.findBySymbol(indexSymbol)
                .orElseThrow(() -> new IllegalStateException(indexSymbol + " saknas i stocks"));
        List<DailyPrice> indexPrices = dailyPriceRepository.findByStockOrderByDateAsc(index);
        Map<LocalDate, RegimeStatus> regimes = regimeHistory.build(indexSymbol, indexPrices);

        // 2. Load every price history, since the ranking compares stocks with each other
        Map<String, List<DailyPrice>> history = new LinkedHashMap<>();
        for (Stock stock : stockRepository.findAll()) {
            if (stock.getType() == StockType.TRADEABLE) {
                history.put(stock.getSymbol(), dailyPriceRepository.findByStockOrderByDateAsc(stock));
            }
        }
        Map<LocalDate, Set<String>> leaders = leaderHistory.build(history, from);
        log.info("Backtest: ledare beräknade för {} dagar", leaders.size());

        // 3. Judge every stock day by day
        BreakoutStats stats = new BreakoutStats();
        int processed = 0;

        for (Map.Entry<String, List<DailyPrice>> entry : history.entrySet()) {
            String symbol = entry.getKey();
            List<DailyPrice> prices = entry.getValue();
            try {
                List<BreakoutDay> days = stockHistoryEvaluator.evaluate(symbol, prices, regimes, from)
                        .stream()
                        .map(day -> applyLeaderRule(day, leaders))
                        .toList();
                stats.recordAll(days);
                stats.recordTrades(simulateTrades(symbol, prices, days, stats));
            } catch (Exception e) {
                log.warn("Backtest misslyckades för {}: {}", symbol, e.getMessage());
            }
            if (++processed % 50 == 0) {
                log.info("Backtest: {}/{}", processed, history.size());
            }
        }

        log.info("Backtest klar på {} s, {} signaler och nästan-träffar, {} simulerade affärer",
                Duration.between(started, Instant.now()).toSeconds(),
                stats.interestingDays().size(),
                stats.trades().size());
        return stats;
    }

    /** The live system only scans relative strength leaders. */
    private BreakoutDay applyLeaderRule(BreakoutDay day, Map<LocalDate, Set<String>> leaders) {
        boolean isLeader = leaders.getOrDefault(day.date(), Set.of()).contains(day.symbol());
        return isLeader ? day : day.asNotLeader();
    }

    /**
     * Turns one stock's signal days into simulated trades, and records what
     * happened to every signal. One trade at a time per regime: while a trade is
     * open, new signals in the same regime are ignored, like in the live system.
     * RISK_ON and RISK_OFF are kept apart so the informational RISK_OFF trades
     * never block what the live system would buy.
     */
    List<SimulatedTrade> simulateTrades(String symbol, List<DailyPrice> prices,
                                        List<BreakoutDay> days, BreakoutStats stats) {
        // Position of each date in prices, so a signal date can be turned into an index
        Map<LocalDate, Integer> indexByDate = new HashMap<>();
        for (int i = 0; i < prices.size(); i++) {
            indexByDate.put(prices.get(i).getDate(), i);
        }

        List<SimulatedTrade> trades = new ArrayList<>();
        Map<RegimeStatus, LocalDate> busyUntil = new EnumMap<>(RegimeStatus.class);

        for (BreakoutDay day : days) {
            if (!day.isSignal()) {
                continue;
            }

            // A trade in this regime is still open on the signal day: ignore the signal
            LocalDate openUntil = busyUntil.get(day.regime());
            if (openUntil != null && day.date().isBefore(openUntil)) {
                stats.recordOutcome(day, EntryOutcome.TRADE_OPEN);
                continue;
            }

            int signalIndex = indexByDate.get(day.date());
            Optional<TradeSimulator.TradeEntry> entry = tradeSimulator.findEntry(prices, signalIndex);
            if (entry.isEmpty()) {
                stats.recordOutcome(day, tradeSimulator.rejectionReason(prices, signalIndex));
                continue;
            }

            stats.recordOutcome(day, EntryOutcome.FILLED);
            SimulatedTrade trade = tradeSimulator.runTrade(symbol, day.regime(), prices,
                    signalIndex, entry.get());
            trades.add(trade);
            busyUntil.put(day.regime(), trade.exitDate());
        }
        return trades;
    }
}