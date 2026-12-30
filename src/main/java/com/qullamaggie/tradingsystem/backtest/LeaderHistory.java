package com.qullamaggie.tradingsystem.backtest;

import com.qullamaggie.tradingsystem.data.entity.DailyPrice;
import com.qullamaggie.tradingsystem.universe.RelativeStrengthRanker;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;

/**
 * Relative strength leaders for every historical day, using only prices up to
 * and including that day. Same rule as the live system.
 */
@Component
public class LeaderHistory {

    private final RelativeStrengthRanker ranker;

    public LeaderHistory(RelativeStrengthRanker ranker) {
        this.ranker = ranker;
    }

    /**
     * @param history prices per symbol, oldest first
     * @param from    first day to rank; earlier days are only used as history
     */
    public Map<LocalDate, Set<String>> build(Map<String, List<DailyPrice>> history, LocalDate from) {
        // Alla handelsdagar, sorterade och utan dubbletter
        TreeSet<LocalDate> days = new TreeSet<>();
        for (List<DailyPrice> prices : history.values()) {
            for (DailyPrice price : prices) {
                if (!price.getDate().isBefore(from)) {
                    days.add(price.getDate());
                }
            }
        }

        Map<LocalDate, Set<String>> leadersByDay = new HashMap<>();
        Map<String, Integer> endBySymbol = new HashMap<>();   // hur många rader som hunnit bli kända

        for (LocalDate day : days) {
            Map<String, List<DailyPrice>> upToDay = new HashMap<>();

            for (Map.Entry<String, List<DailyPrice>> entry : history.entrySet()) {
                String symbol = entry.getKey();
                List<DailyPrice> prices = entry.getValue();

                int end = endBySymbol.getOrDefault(symbol, 0);
                while (end < prices.size() && !prices.get(end).getDate().isAfter(day)) {
                    end++;
                }
                endBySymbol.put(symbol, end);

                // Bara aktier som faktiskt handlades den här dagen rankas
                if (end > 0 && prices.get(end - 1).getDate().equals(day)) {
                    upToDay.put(symbol, prices.subList(0, end));
                }
            }
            leadersByDay.put(day, ranker.findLeaders(upToDay));
        }
        return leadersByDay;
    }
}