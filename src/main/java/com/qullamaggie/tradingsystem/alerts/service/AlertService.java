package com.qullamaggie.tradingsystem.alerts.service;

import com.qullamaggie.tradingsystem.alerts.AccountConfig;
import com.qullamaggie.tradingsystem.alerts.PositionSizeCalculator;
import com.qullamaggie.tradingsystem.data.dto.IntradaySnapshot;
import com.qullamaggie.tradingsystem.data.entity.*;
import com.qullamaggie.tradingsystem.data.provider.MarketDataProvider;
import com.qullamaggie.tradingsystem.data.repository.AlertRepository;
import com.qullamaggie.tradingsystem.data.repository.DailyPriceRepository;
import com.qullamaggie.tradingsystem.scanner.EpisodicPivotScanConfig;
import com.qullamaggie.tradingsystem.scanner.ParabolicTriggerType;
import com.qullamaggie.tradingsystem.data.repository.IndicatorRepository;
import com.qullamaggie.tradingsystem.data.repository.ScanResultRepository;
import com.qullamaggie.tradingsystem.market.service.MarketRegimeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Turns breakout scan results into actionable alerts:
 * derives entry and stop levels, calculates position size,
 * and persists an Alert for the user to act on.
 */
@Service
public class AlertService {
    private final ScanResultRepository scanResultRepository;
    private final IndicatorRepository indicatorRepository;
    private final AlertRepository alertRepository;
    private final PositionSizeCalculator positionSizeCalculator;
    private final MarketDataProvider marketDataProvider;
    private final DailyPriceRepository dailyPriceRepository;
    private final MarketRegimeService marketRegimeService;
    private final AccountConfig accountConfig;
    private final int parabolicLookbackDays;
    private final BigDecimal parabolicStopMarginPercent;
    private final EpisodicPivotScanConfig episodicPivotConfig;
    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    public AlertService(ScanResultRepository scanResultRepository,
                        IndicatorRepository indicatorRepository,
                        AlertRepository alertRepository,
                        PositionSizeCalculator positionSizeCalculator,
                        MarketDataProvider marketDataProvider,
                        DailyPriceRepository dailyPriceRepository,
                        MarketRegimeService marketRegimeService,
                        AccountConfig accountConfig,
                        @Value("${trading.scanner.parabolic.lookback-days}") int parabolicLookbackDays,
                        @Value("${trading.scanner.parabolic.stop-margin-percent}") BigDecimal parabolicStopMarginPercent, EpisodicPivotScanConfig episodicPivotConfig) {
        this.scanResultRepository = scanResultRepository;
        this.indicatorRepository = indicatorRepository;
        this.alertRepository = alertRepository;
        this.positionSizeCalculator = positionSizeCalculator;
        this.marketDataProvider = marketDataProvider;
        this.dailyPriceRepository = dailyPriceRepository;
        this.marketRegimeService = marketRegimeService;
        this.accountConfig = accountConfig;
        this.parabolicLookbackDays = parabolicLookbackDays;
        this.parabolicStopMarginPercent = parabolicStopMarginPercent;
        this.episodicPivotConfig = episodicPivotConfig;
    }
    /**
     * Creates an alert from a single scan result.
     * Skips the scan if a pending (NEW) alert already exists for the stock,
     * to avoid duplicate signals. Delegates to the setup-specific alert logic
     * based on the scan result's setup type.
     *
     * @param scanResult the scan result to turn into an alert
     */
    public void createAlertFromScan(ScanResult scanResult) {
        Stock stock = scanResult.getStock();

        // Skip if there already exists a pending alert for the stock
        if (alertRepository.existsByStockAndStatus(stock, AlertStatus.NEW)) {
            return;
        }

        // Move to correct logic based on setup type
        switch (scanResult.getSetupType()) {
            case BREAKOUT -> createBreakoutAlert(stock);
            case EPISODIC_PIVOT -> createEpisodicPivotAlert(stock);
            case PARABOLIC_SHORT -> { /* alerts skapas enbart intradag, vid bekräftad trigger */ }
        }
    }

    /**
     * Creates an episodic pivot alert for the given stock.
     *
     * @param stock the stock to create an episodic pivot alert for
     */
    private void createEpisodicPivotAlert(Stock stock) {
        // EP entry = ORH, stop = intraday low, then ADR-validate and size like breakout.
        IntradaySnapshot snapshot = marketDataProvider.fetchIntradaySnapshot(stock.getSymbol());

        if (snapshot == null) {
            return;
        }

        Optional<Indicator> latestIndicator = indicatorRepository.findTop1ByStockOrderByDateDesc(stock);
        if (latestIndicator.isEmpty()) {
            return;
        }
        Indicator indicator = latestIndicator.get();

        BigDecimal entry = snapshot.openingRangeHigh();
        BigDecimal stop = snapshot.intradayLow();

        BigDecimal riskDistancePercent = entry.subtract(stop).abs().divide(entry, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));

        // Stop = dagens lägsta, högst 1 x ADR bort. I RISK_OFF krävs en tajtare
        // stop (standard 0,5 x ADR), annars ingen signal
        BigDecimal maxStopDistance = isRiskOn()
                ? indicator.getAdr20()
                : indicator.getAdr20().multiply(episodicPivotConfig.riskOffMaxStopAdr());
        if (riskDistancePercent.compareTo(maxStopDistance) > 0) {
            return;
        }

        BigDecimal riskPercent = currentRiskPercent();
        int shares = positionSizeCalculator.calculateShares(accountConfig.size(), riskPercent, entry,
                stop, accountConfig.maxPositionPercent());

        Alert alert = new Alert();
        alert.setStock(stock);
        alert.setType("EPISODIC_PIVOT_BUY");
        alert.setEntryPrice(entry);
        alert.setStopPrice(stop);
        alert.setShares(shares);
        alert.setRiskPercent(riskPercent);
        alert.setPrice(entry);
        alert.setMessage("Episodic pivot buy: " + shares + " shares, entry " + entry + ", stop " + stop);
        alertRepository.save(alert);
    }

    /**
     * Creates a breakout buy alert for the given stock.
     * Entry is the consolidation high (breakout level). Stop is the low of the
     * signal day, i.e. the latest daily bar.
     * <p>
     * Deviation: Kullamägi puts the stop at the low of the entry day, and the
     * methodology document at the consolidation low. The entry day's low before
     * the breakout cannot be known from daily bars, and the consolidation low is
     * usually wider than the ADR. The signal day's low is the closest daily
     * approximation of "lows of the day", and the backtest uses the same rule.
     * <p>
     * Rejects the trade if the entry-to-stop distance exceeds the stock's ADR
     * (per the methodology's ADR validation rule).
     *
     * @param stock the stock to create a breakout alert for
     */
    public void createBreakoutAlert(Stock stock) {
        Optional<Indicator> latestIndicator = indicatorRepository.findTop1ByStockOrderByDateDesc(stock);
        if (latestIndicator.isEmpty()) {
            return;
        }
        Indicator indicator = latestIndicator.get();

        BigDecimal entry = indicator.getConsolidationHigh();
        if (entry == null) {
            return;   // ingen giltig flagga identifierad
        }
        Optional<DailyPrice> latestPrice = dailyPriceRepository.findTop1ByStockOrderByDateDesc(stock);
        if (latestPrice.isEmpty()) {
            return;
        }

        BigDecimal stop = latestPrice.get().getLow();

        BigDecimal riskDistancePercent = entry.subtract(stop).abs().divide(entry, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        if (riskDistancePercent.compareTo(indicator.getAdr20()) > 0) {
            return;
        }

        BigDecimal riskPercent = currentRiskPercent();
        int shares = positionSizeCalculator.calculateShares(accountConfig.size(), riskPercent, entry,
                stop, accountConfig.maxPositionPercent());

        Alert alert = new Alert();
        alert.setStock(stock);
        alert.setType("BREAKOUT_BUY");
        alert.setEntryPrice(entry);
        alert.setStopPrice(stop);
        alert.setShares(shares);
        alert.setRiskPercent(riskPercent);
        alert.setPrice(entry);
        alert.setMessage("Breakout buy: " + shares + " shares, entry " + entry + ", stop " + stop);
        alertRepository.save(alert);
    }

    /**
     * Creates alerts for all scan results that don't already have a pending alert.
     */
    public void createAlertsForAllScans() {
        // Bara dagens scanresultat - äldre signaler är inte längre aktuella,
        // och deras indikatorer kan ha ändrats sedan dess
        List<ScanResult> scans = scanResultRepository.findByScannedAtAfter(LocalDate.now().atStartOfDay());
        for (ScanResult scan : scans) {
            try {
                createAlertFromScan(scan);
            } catch (Exception e) {
                log.warn("Kunde inte skapa alert för {}: {}", scan.getStock().getSymbol(), e.getMessage());
            }
        }
        log.info("Alerts: {} scanresultat behandlade", scans.size());
    }

    /** True only when the stored regime is RISK_ON; no regime yet counts as RISK_OFF. */
    private boolean isRiskOn() {
        return marketRegimeService.getLatest()
                .map(regime -> regime.getStatus() == RegimeStatus.RISK_ON)
                .orElse(false);
    }

    /**
     * Risk per trade depends on the market regime: the source specifies a
     * defensive default with an offensive setting when conditions are
     * constructive. Falls back to defensive when no regime has been assessed.
     */
    private BigDecimal currentRiskPercent() {
        return isRiskOn() ? accountConfig.riskPercentOffensive() : accountConfig.riskPercentDefensive();
    }

    /**
     * Creates a parabolic short alert at a confirmed intraday trigger. Entry is the
     * actual trigger level; stop sits just above the run-up high. Called by
     * ParabolicIntradayService, never from the evening pipeline.
     */
    public void createParabolicShortAlert(Stock stock, ParabolicTriggerType trigger, BigDecimal entry) {
        Optional<Indicator> latestIndicator = indicatorRepository.findTop1ByStockOrderByDateDesc(stock);
        List<DailyPrice> prices = dailyPriceRepository.findByStockOrderByDateDesc(stock);
        if (latestIndicator.isEmpty() || prices.size() < parabolicLookbackDays) {
            return;
        }

        BigDecimal stop = stopAboveDayHigh(prices.getFirst().getHigh());
        BigDecimal riskDistancePercent = entry.subtract(stop).abs()
                .divide(entry, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));
        if (riskDistancePercent.compareTo(latestIndicator.get().getAdr20()) > 0) {
            return;
        }

        BigDecimal riskPercent = currentRiskPercent();
        int shares = positionSizeCalculator.calculateShares(accountConfig.size(), riskPercent, entry,
                stop, accountConfig.maxPositionPercent());

        Alert alert = new Alert();
        alert.setStock(stock);
        alert.setType(trigger.alertType());
        alert.setEntryPrice(entry);
        alert.setStopPrice(stop);
        alert.setShares(shares);
        alert.setPrice(entry);
        alert.setRiskPercent(riskPercent);
        alert.setMessage("Parabolic short (" + trigger + "): " + shares + " shares, entry " + entry + ", stop " + stop);
        alertRepository.save(alert);
    }


    /**
     * Stop sits just above the day's high. The source document places it above the
     * entire run-up's peak, but Kullamägi himself uses the high of the day (or a
     * VWAP reclaim on that trigger) - the run-up's peak would put the stop far
     * beyond 1 x ADR and make every signal invalid.
     *
     * @param latestHigh the most recent day's high
     */
    private BigDecimal stopAboveDayHigh(BigDecimal latestHigh) {
        BigDecimal margin = latestHigh
                .multiply(parabolicStopMarginPercent)
                .divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
        return latestHigh.add(margin);
    }
}
