package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.RegimeStatus;
import com.qullamaggie.tradingsystem.scanner.BreakoutCriterion;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Writes backtest results as semicolon-separated files, which
 * Swedish Excel opens straight into columns.
 */
@Component
public class BacktestCsvWriter {

    private static final String SEP = ";";

    public Path writeSummary(BreakoutStats stats, Path file) throws IOException {
        List<String> lines = new ArrayList<>();

        // Header
        List<String> header = new ArrayList<>(List.of("year", "judged_days", "outside_universe",
                "no_flag", "evaluated", "signals", "signals_risk_on", "not_leader"));
        for (BreakoutCriterion c : BreakoutCriterion.values()) {
            header.add("failed_" + c.name());
            header.add("near_miss_" + c.name());
        }
        lines.add(String.join(SEP, header));

        // One row per year
        for (Map.Entry<Integer, YearStats> entry : stats.byYear().entrySet()) {
            YearStats y = entry.getValue();
            List<String> row = new ArrayList<>();
            row.add(String.valueOf(entry.getKey()));
            row.add(String.valueOf(y.judgedDays()));
            row.add(String.valueOf(y.outsideUniverse()));
            row.add(String.valueOf(y.noFlag()));
            row.add(String.valueOf(y.evaluated()));
            row.add(String.valueOf(y.signals()));
            row.add(String.valueOf(y.signalsRiskOn()));
            row.add(String.valueOf(y.notLeader()));
            for (BreakoutCriterion c : BreakoutCriterion.values()) {
                row.add(String.valueOf(y.failed(c)));
                row.add(String.valueOf(y.nearMiss(c)));
            }
            lines.add(String.join(SEP, row));
        }

        Files.createDirectories(file.getParent());
        Files.write(file, lines);
        return file;
    }

    public Path writeSignals(BreakoutStats stats, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(String.join(SEP, "symbol", "date", "regime", "type", "failed_criterion"));

        for (BreakoutDay day : stats.interestingDays()) {
            String type = day.isSignal() ? "SIGNAL" : "NEAR_MISS";
            String failed = day.isNearMiss()
                    ? day.failed().iterator().next().name()
                    : "";

            lines.add(String.join(SEP,
                    day.symbol(),
                    day.date().toString(),
                    day.regime().name(),
                    type,
                    failed));
        }

        Files.createDirectories(file.getParent());
        Files.write(file, lines);
        return file;
    }

    public Path writeTrades(BreakoutStats stats, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(String.join(SEP, "symbol", "regime", "signal_date", "entry_date", "entry_price",
                "initial_stop", "trimmed", "exit_date", "exit_reason", "result_r"));

        for (SimulatedTrade t : stats.trades()) {
            lines.add(String.join(SEP,
                    t.symbol(),
                    t.regime().name(),
                    t.signalDate().toString(),
                    t.entryDate().toString(),
                    decimal(t.entryPrice()),
                    decimal(t.initialStop()),
                    String.valueOf(t.trimmed()),
                    t.exitDate().toString(),
                    t.exitReason().name(),
                    decimal(t.resultR())));
        }

        Files.createDirectories(file.getParent());
        Files.write(file, lines);
        return file;
    }

    public Path writeTradeSummary(BreakoutStats stats, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(String.join(SEP, "regime", "year", "trades", "wins", "win_rate",
                "avg_win_r", "avg_loss_r", "expectancy_r", "total_r"));

        // regime -> year -> trades, both levels sorted
        Map<RegimeStatus, Map<Integer, List<SimulatedTrade>>> grouped = stats.trades().stream()
                .collect(Collectors.groupingBy(SimulatedTrade::regime, TreeMap::new,
                        Collectors.groupingBy(t -> t.entryDate().getYear(), TreeMap::new,
                                Collectors.toList())));

        for (Map.Entry<RegimeStatus, Map<Integer, List<SimulatedTrade>>> regime : grouped.entrySet()) {
            List<SimulatedTrade> allYears = new ArrayList<>();
            for (Map.Entry<Integer, List<SimulatedTrade>> year : regime.getValue().entrySet()) {
                lines.add(summaryRow(regime.getKey().name(), String.valueOf(year.getKey()),
                        TradeSummary.of(year.getValue())));
                allYears.addAll(year.getValue());
            }
            lines.add(summaryRow(regime.getKey().name(), "ALL", TradeSummary.of(allYears)));
        }

        Files.createDirectories(file.getParent());
        Files.write(file, lines);
        return file;
    }

    /** Counts what happened to the signals, per regime and year. */
    public Path writeOutcomes(BreakoutStats stats, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        List<String> header = new ArrayList<>(List.of("regime", "year", "signals"));
        for (EntryOutcome outcome : EntryOutcome.values()) {
            header.add(outcome.name());
        }
        lines.add(String.join(SEP, header));

        // regime -> year -> outcomes, both levels sorted
        Map<RegimeStatus, Map<Integer, List<SignalOutcome>>> grouped = stats.outcomes().stream()
                .collect(Collectors.groupingBy(SignalOutcome::regime, TreeMap::new,
                        Collectors.groupingBy(o -> o.date().getYear(), TreeMap::new,
                                Collectors.toList())));

        for (Map.Entry<RegimeStatus, Map<Integer, List<SignalOutcome>>> regime : grouped.entrySet()) {
            List<SignalOutcome> allYears = new ArrayList<>();
            for (Map.Entry<Integer, List<SignalOutcome>> year : regime.getValue().entrySet()) {
                lines.add(outcomeRow(regime.getKey().name(), String.valueOf(year.getKey()), year.getValue()));
                allYears.addAll(year.getValue());
            }
            lines.add(outcomeRow(regime.getKey().name(), "ALL", allYears));
        }

        Files.createDirectories(file.getParent());
        Files.write(file, lines);
        return file;
    }

    private String outcomeRow(String regime, String year, List<SignalOutcome> outcomes) {
        List<String> row = new ArrayList<>(List.of(regime, year, String.valueOf(outcomes.size())));
        for (EntryOutcome outcome : EntryOutcome.values()) {
            long count = outcomes.stream().filter(o -> o.outcome() == outcome).count();
            row.add(String.valueOf(count));
        }
        return String.join(SEP, row);
    }

    private String summaryRow(String regime, String year, TradeSummary s) {
        return String.join(SEP, regime, year,
                String.valueOf(s.trades()), String.valueOf(s.wins()),
                decimal(s.winRate()), decimal(s.avgWinR()), decimal(s.avgLossR()),
                decimal(s.expectancyR()), decimal(s.totalR()));
    }

    /** Decimal comma, which Swedish Excel reads as a number. */
    private String decimal(BigDecimal value) {
        return value.toPlainString().replace('.', ',');
    }
}