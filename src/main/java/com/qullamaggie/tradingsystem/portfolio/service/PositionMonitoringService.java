package com.qullamaggie.tradingsystem.portfolio.service;

import com.qullamaggie.tradingsystem.data.entity.*;
import com.qullamaggie.tradingsystem.data.repository.*;
import com.qullamaggie.tradingsystem.portfolio.PositionSummary;
import com.qullamaggie.tradingsystem.portfolio.SellRuleConfig;
import com.qullamaggie.tradingsystem.portfolio.SellRuleEvaluator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class PositionMonitoringService {
    private final PositionRepository positionRepository;
    private final TransactionRepository transactionRepository;
    private final IndicatorRepository indicatorRepository;
    private final PositionAlertRepository positionAlertRepository;
    private final SellRuleEvaluator sellRuleEvaluator;
    private final PositionSummaryProvider positionSummaryProvider;
    private final SellRuleConfig sellRuleConfig;
    private final DailyPriceRepository dailyPriceRepository;
    private static final Logger log = LoggerFactory.getLogger(PositionMonitoringService.class);

    public PositionMonitoringService(PositionRepository positionRepository, TransactionRepository transactionRepository,
                                     IndicatorRepository indicatorRepository, PositionAlertRepository positionAlertRepository,
                                     SellRuleEvaluator sellRuleEvaluator, PositionSummaryProvider positionSummaryProvider, SellRuleConfig sellRuleConfig, DailyPriceRepository dailyPriceRepository) {
        this.positionRepository = positionRepository;
        this.transactionRepository = transactionRepository;
        this.indicatorRepository = indicatorRepository;
        this.positionAlertRepository = positionAlertRepository;
        this.sellRuleEvaluator = sellRuleEvaluator;
        this.positionSummaryProvider = positionSummaryProvider;
        this.sellRuleConfig = sellRuleConfig;
        this.dailyPriceRepository = dailyPriceRepository;
    }

    public void monitorAllOpenPositions() {
        for (Position position : positionRepository.findByStatus(PositionStatus.OPEN)) {
            try {
                monitorPosition(position);
            } catch (Exception e) {
                log.warn("Positionsbevakning misslyckades för {}: {}",
                        position.getStock().getSymbol(), e.getMessage());
            }
        }
    }

    private void monitorPosition(Position position) {
        List<Transaction> transactions = transactionRepository.findByPositionOrderByExecutedAtAsc(position);
        PositionSummary summary = positionSummaryProvider.buildSummary(position);
        BigDecimal maValue = getMaValue(position);

        if (sellRuleEvaluator.shouldMoveStopToBreakeven(position, transactions)) {
            position.setStopPrice(summary.averagePrice());
            positionRepository.save(position);
            createAlertIfNotExists(position, PositionAlertType.MOVE_STOP_TO_BREAKEVEN, position.getStopPrice());
        }

        int tradingDaysHeld = (int) dailyPriceRepository.countByStockAndDateAfter(
                position.getStock(), position.getOpenedAt().toLocalDate());

        if (sellRuleEvaluator.shouldTrim(position, transactions, summary, tradingDaysHeld)) {
            createAlertIfNotExists(position, PositionAlertType.TRIM, null);
        }

        Optional<BigDecimal> trailingStop = sellRuleEvaluator.calculateNewTrailingStop(position, maValue);

        if (trailingStop.isPresent()) {
            BigDecimal newStopPrice = trailingStop.get();
            position.setStopPrice(newStopPrice);
            positionRepository.save(position);
            createAlertIfNotExists(position, PositionAlertType.TRAILING_STOP_UPDATE, newStopPrice);
        }

        if (sellRuleEvaluator.shouldExit(transactions, maValue, summary.currentPrice())) {
            createAlertIfNotExists(position, PositionAlertType.EXIT, null);
        }

    }

    private BigDecimal getMaValue(Position position) {
        Indicator indicator = indicatorRepository.findTop1ByStockOrderByDateDesc(position.getStock())
                .orElseThrow(() -> new IllegalStateException(
                        "Ingen indikatordata tillgänglig för " + position.getStock().getSymbol()));

        return sellRuleConfig.maPeriod() == 20 ? indicator.getMa20() : indicator.getMa10();
    }

    private void createAlertIfNotExists(Position position, PositionAlertType type, BigDecimal suggestedStopPrice) {
        if (!positionAlertRepository.existsByPositionAndTypeAndStatus(position, type, AlertStatus.NEW)) {
            PositionAlert alert = new PositionAlert();
            alert.setPosition(position);
            alert.setType(type);
            alert.setSuggestedStopPrice(suggestedStopPrice);
            alert.setStatus(AlertStatus.NEW);
            alert.setCreatedAt(LocalDateTime.now());
            positionAlertRepository.save(alert);
        }
    }
}
