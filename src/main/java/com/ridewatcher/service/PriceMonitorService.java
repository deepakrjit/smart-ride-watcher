package com.ridewatcher.service;

import com.ridewatcher.agent.DataCollectionAgent;
import com.ridewatcher.agent.DecisionAgent;
import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.AlertDecision;
import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import com.ridewatcher.normalizer.PriceNormalizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Orchestrates one full monitoring cycle:
 *   fetch → normalize → store → decide → notify
 *
 * Called by the Scheduler every 2 minutes within the active time window.
 * All agents run sequentially to avoid overwhelming targets with concurrent
 * browser sessions.  For parallel execution, wrap agent calls with CompletableFuture.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PriceMonitorService {

    private final AppConfig               config;
    private final List<DataCollectionAgent> agents;     // Spring injects all @Component impls
    private final PriceNormalizer         normalizer;
    private final MemoryService           memory;
    private final DecisionAgent           decision;
    private final NotificationService     notification;

    public void runCycle() {
        log.info("[MONITOR] ── Starting price-check cycle ──────────────────────────");

        // ── 1. Fetch from each platform ──────────────────────────────────
        List<RidePrice> uberPrices = fetchFrom("UBER");
        List<RidePrice> lyftPrices = fetchFrom("LYFT");

        // ── 2. Normalize into a unified snapshot ─────────────────────────
        RideSnapshot snapshot = normalizer.normalize(
            config.getPickupAddress(),
            config.getDropAddress(),
            uberPrices,
            lyftPrices
        );

        // ── 3. Persist to rolling memory window ──────────────────────────
        memory.save(snapshot);

        // ── 4. Retrieve history for trend analysis ───────────────────────
        List<RideSnapshot> history = memory.getHistory(config.getHistorySize());

        // ── 5. Apply decision rules ───────────────────────────────────────
        AlertDecision alertDecision = decision.evaluate(snapshot, history);

        // ── 6. Dispatch notifications ─────────────────────────────────────
        notification.send(alertDecision);

        log.info("[MONITOR] ── Cycle complete (history={}) ─────────────────────────",
            memory.size());
    }

    private List<RidePrice> fetchFrom(String platform) {
        DataCollectionAgent agent = agents.stream()
            .filter(a -> a.getPlatformName().equalsIgnoreCase(platform))
            .findFirst()
            .orElse(null);

        if (agent == null) {
            log.warn("[MONITOR] No agent registered for platform: {}", platform);
            return List.of(RidePrice.unavailable(platform, "No agent registered"));
        }

        if (!agent.isAvailable()) {
            log.warn("[MONITOR] Agent for {} reports unavailable", platform);
            return List.of(RidePrice.unavailable(platform, "Agent unavailable"));
        }

        try {
            List<RidePrice> prices = agent.fetchPrices(
                config.getPickupAddress(),
                config.getDropAddress()
            );
            log.info("[MONITOR] {} returned {} option(s)", platform, prices.size());
            return prices;
        } catch (Exception e) {
            log.error("[MONITOR] Unexpected error from {} agent: {}", platform, e.getMessage(), e);
            return List.of(RidePrice.unavailable(platform, e.getMessage()));
        }
    }
}
