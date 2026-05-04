package com.ridewatcher.controller;

import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import com.ridewatcher.scheduler.RideWatcherScheduler;
import com.ridewatcher.service.MemoryService;
import io.github.resilience4j.ratelimiter.annotation.RateLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * REST API for inspecting price history and triggering manual cycles.
 *
 * All endpoints require a valid X-API-Key header (enforced by SecurityConfig).
 *
 * Endpoints:
 *   GET    /api/prices/history   — all stored snapshots (newest first)
 *   GET    /api/prices/latest    — the most recent snapshot
 *   GET    /api/prices/stats     — rolling average, historical low
 *   POST   /api/prices/trigger   — run a cycle immediately (rate-limited: 5/min)
 *   DELETE /api/prices/history   — clear all stored history
 */
@Slf4j
@RestController
@RequestMapping("/api/prices")
@RequiredArgsConstructor
public class PriceHistoryController {

    private final MemoryService        memory;
    private final RideWatcherScheduler scheduler;

    /** Full price history — newest first, up to historySize entries. */
    @GetMapping("/history")
    public ResponseEntity<List<RideSnapshot>> history() {
        return ResponseEntity.ok(memory.getAll());
    }

    /** Most recently collected snapshot. */
    @GetMapping("/latest")
    public ResponseEntity<?> latest() {
        Optional<RideSnapshot> snap = memory.getLatest();
        if (snap.isEmpty()) {
            return ResponseEntity.ok(Map.of("message", "No data collected yet"));
        }
        return ResponseEntity.ok(snap.get());
    }

    /** Aggregate statistics across stored history. */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> stats() {
        Optional<RidePrice> low = memory.getHistoricalLowest();
        return ResponseEntity.ok(Map.of(
            "storedSnapshots", memory.size(),
            "rollingAverage",  String.format("$%.2f", memory.getRollingAverage()),
            "historicalLow",   low.map(p -> Map.of(
                "platform", p.getPlatform(),
                "rideType", p.getRideType(),
                "price",    p.getPriceDisplay() != null ? p.getPriceDisplay()
                              : String.format("$%.2f", p.getPrice())
            )).orElse(Map.of("message", "No data yet"))
        ));
    }

    /**
     * Runs a full monitoring cycle immediately regardless of time window.
     * Rate-limited to 5 calls per minute to prevent hammering scrape targets.
     */
    @PostMapping("/trigger")
    @RateLimiter(name = "triggerEndpoint", fallbackMethod = "triggerRateLimited")
    public ResponseEntity<Map<String, String>> trigger() {
        log.info("[API] Manual trigger requested");
        try {
            scheduler.triggerNow();
            return ResponseEntity.ok(Map.of(
                "status",  "ok",
                "message", "Cycle triggered — check /api/prices/latest for results"
            ));
        } catch (Exception e) {
            log.error("[API] Manual trigger failed: {}", e.getMessage(), e);
            return ResponseEntity.internalServerError()
                .body(Map.of("status", "error", "message", e.getMessage()));
        }
    }

    // Fallback return type must match trigger() exactly — ResponseEntity<Map<String,String>>
    public ResponseEntity<Map<String, String>> triggerRateLimited(Throwable t) {
        log.warn("[API] Rate limit exceeded on POST /trigger");
        return ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .body(Map.of("error", "Too many requests — maximum 5 manual triggers per minute"));
    }

    /** Clear all stored history. */
    @DeleteMapping("/history")
    public ResponseEntity<Map<String, String>> clearHistory() {
        int size = memory.size();
        memory.clear();
        log.info("[API] History cleared ({} snapshots removed)", size);
        return ResponseEntity.ok(Map.of(
            "status",  "cleared",
            "removed", String.valueOf(size)
        ));
    }
}
