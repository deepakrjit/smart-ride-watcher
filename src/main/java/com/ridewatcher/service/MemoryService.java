package com.ridewatcher.service;

import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Thread-safe in-memory rolling window of RideSnapshots.
 *
 * Stores the last N snapshots (configurable via ride-watcher.history-size).
 * The deque head is always the most recent snapshot.
 *
 * Redis integration: swap this service's internals with RedisTemplate<String, RideSnapshot>
 * and serialize with Jackson without changing any caller code.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private final AppConfig config;

    // Head = most recent.  ConcurrentLinkedDeque is thread-safe for our use.
    private final Deque<RideSnapshot> store = new ConcurrentLinkedDeque<>();

    /** Persist a new snapshot, evicting the oldest if over capacity. */
    public void save(RideSnapshot snapshot) {
        store.addFirst(snapshot);
        while (store.size() > config.getHistorySize()) {
            store.removeLast();
        }
        log.debug("[MEMORY] Saved snapshot {} — store size={}/{}",
            snapshot.getId().substring(0, 8), store.size(), config.getHistorySize());
    }

    /** All snapshots, newest first. */
    public List<RideSnapshot> getAll() {
        return new ArrayList<>(store);
    }

    /**
     * Returns the last N snapshots (newest first) *excluding* the most recent
     * one — used by DecisionAgent to compare "current" against "history".
     */
    public List<RideSnapshot> getHistory(int limit) {
        List<RideSnapshot> all = getAll();
        if (all.size() <= 1) return List.of();
        // Skip index 0 (that's the snapshot just saved)
        return all.subList(1, Math.min(all.size(), limit + 1));
    }

    /** The most recently saved snapshot. */
    public Optional<RideSnapshot> getLatest() {
        return Optional.ofNullable(store.peekFirst());
    }

    /** Rolling lowest price seen across all stored snapshots. */
    public Optional<RidePrice> getHistoricalLowest() {
        return store.stream()
            .filter(s -> s.getBestOption() != null && s.getBestOption().getPrice() != null)
            .min((a, b) -> Double.compare(
                a.getBestOption().getPrice(),
                b.getBestOption().getPrice()
            ))
            .map(RideSnapshot::getBestOption);
    }

    /** Rolling average of best prices across all stored snapshots. */
    public double getRollingAverage() {
        return store.stream()
            .filter(s -> s.getBestOption() != null && s.getBestOption().getPrice() != null)
            .mapToDouble(s -> s.getBestOption().getPrice())
            .average()
            .orElse(0.0);
    }

    public int size() { return store.size(); }

    public void clear() { store.clear(); }
}
