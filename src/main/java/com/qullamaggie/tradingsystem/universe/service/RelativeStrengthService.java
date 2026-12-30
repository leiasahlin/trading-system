package com.qullamaggie.tradingsystem.universe.service;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.data.entity.Stock;
import com.qullamaggie.tradingsystem.data.entity.StockType;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.data.repository.StockRepository;
import com.qullamaggie.tradingsystem.indicators.IndicatorCalculator;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthConfig;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthRanker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/**
 * Finds the market's current leaders: the stocks gaining the most over the
 * configured windows. A stock qualifies if it ranks in the top percentile of
 * at least one window, since leadership shows up over different horizons.
 *
 * Runs entirely on stored price history.
 */
@Service
public class RelativeStrengthService {

    private static final Logger log = LoggerFactory.getLogger(RelativeStrengthService.class);

    private final StockRepository stockRepository;
    private final DailyPriceRepository dailyPriceRepository;
    private final RelativeStrengthRanker ranker;

    public RelativeStrengthService(StockRepository stockRepository,
                                   DailyPriceRepository dailyPriceRepository, RelativeStrengthRanker ranker) {
        this.stockRepository = stockRepository;
        this.dailyPriceRepository = dailyPriceRepository;
        this.ranker = ranker;
    }

    /** Symbols ranking in the top percentile of at least one window. */
    public Set<String> findLeaders() {

        List<Stock> stocks = stockRepository.findAll().stream()
                .filter(s -> s.getType() == StockType.TRADEABLE)
                .filter(Stock::isActive)
                .toList();

        Map<String, List<DailyPrice>> history = new HashMap<>();
        for (Stock stock : stocks) {
            history.put(stock.getSymbol(), dailyPriceRepository.findByStockOrderByDateAsc(stock));
        }

        Set<String> leaders = ranker.findLeaders(history);
        log.info("Relativ styrka: {} av {} aktier är ledare", leaders.size(), stocks.size());
        return leaders;
    }
}