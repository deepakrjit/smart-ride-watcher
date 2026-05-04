package com.ridewatcher.agent;

import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.AlertDecision;
import com.ridewatcher.model.AlertDecision.AlertType;
import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Applies business rules to a fresh RideSnapshot and the rolling history
 * to decide whether to fire a notification.
 *
 * Rules (all independent — multiple can fire simultaneously):
 *   1. BELOW_THRESHOLD  — best price < configured threshold (default $20)
 *   2. HISTORICAL_LOW   — best price is ≤ every price in the last N snapshots
 *   3. SURGE_DETECTED   — best price > surgeMultiplier × rolling average
 *   4. SURGE_CLEARED    — previous snapshot had surge; this one does not
 *
 * If ≥2 positive rules fire, alertType is promoted to BEST_DEAL.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DecisionAgent {

    private final AppConfig config;

    public AlertDecision evaluate(RideSnapshot current, List<RideSnapshot> history) {
        List<String> reasons  = new ArrayList<>();
        AlertType    type     = AlertType.INFO;
        int          positive = 0;

        RidePrice best = current.getBestOption();

        if (!current.isAnyAvailable() || best == null) {
            return noAlert(current, "No ride prices available this cycle");
        }

        // ── Rule 1: Price below threshold ─────────────────────────────────
        if (best.getPrice() != null && best.getPrice() < config.getPriceThreshold()) {
            reasons.add(String.format(
                "Price $%.2f is below your $%.2f threshold",
                best.getPrice(), config.getPriceThreshold()
            ));
            type = AlertType.BELOW_THRESHOLD;
            positive++;
        }

        // ── Rule 2: Historical low ─────────────────────────────────────────
        if (isHistoricalLow(best, history)) {
            reasons.add(String.format(
                "Price $%.2f is the lowest in the last %d readings",
                best.getPrice(), history.size()
            ));
            type = AlertType.HISTORICAL_LOW;
            positive++;
        }

        // ── Rule 3: Surge detected ─────────────────────────────────────────
        if (isSurge(best, history)) {
            double avg = rollingAverage(history);
            reasons.add(String.format(
                "Surge detected! $%.2f is %.1fx above the $%.2f rolling average",
                best.getPrice(), best.getPrice() / avg, avg
            ));
            type = AlertType.SURGE_DETECTED;
            // Surge is informational — it does NOT count toward positive signals
        }

        // ── Rule 4: Surge cleared ──────────────────────────────────────────
        if (surgeJustCleared(current, history)) {
            reasons.add("Surge pricing has cleared — prices are back to normal");
            type = AlertType.SURGE_CLEARED;
            positive++;
        }

        // ── Promote to BEST_DEAL when multiple positive signals ────────────
        if (positive >= 2) {
            type = AlertType.BEST_DEAL;
        }

        boolean shouldAlert = !reasons.isEmpty() && type != AlertType.INFO;

        String message = reasons.isEmpty()
            ? String.format("No alert — best price $%.2f via %s", best.getPrice(), best.getPlatform())
            : buildMessage(best, type, reasons);
        log.info("[DECISION] shouldAlert={} type={} — {}", shouldAlert, type, message);

        return AlertDecision.builder()
            .shouldAlert(shouldAlert)
            .alertType(type)
            .message(message)
            .recommendedRide(best)
            .snapshot(current)
            .reasons(reasons)
            .decidedAt(LocalDateTime.now())
            .build();
    }

    // ─── Rules ──────────────────────────────────────────────────────────────

    private boolean isHistoricalLow(RidePrice current, List<RideSnapshot> history) {
        if (current.getPrice() == null || history.isEmpty()) return false;
        return history.stream()
            .filter(s -> s.getBestOption() != null && s.getBestOption().getPrice() != null)
            .allMatch(s -> current.getPrice() <= s.getBestOption().getPrice());
    }

    private boolean isSurge(RidePrice current, List<RideSnapshot> history) {
        if (current.getPrice() == null || history.size() < 3) return false;
        double avg = rollingAverage(history);
        if (avg <= 0) return false;
        return current.getPrice() > avg * config.getSurgeDetectionMultiplier();
    }

    private boolean surgeJustCleared(RideSnapshot current, List<RideSnapshot> history) {
        if (history.isEmpty()) return false;
        RideSnapshot prev = history.get(0); // most recent in history
        boolean prevHadSurge = prev.getBestOption() != null && prev.getBestOption().isSurgeActive();
        boolean nowNormal    = current.getBestOption() != null && !current.getBestOption().isSurgeActive();
        return prevHadSurge && nowNormal;
    }

    private double rollingAverage(List<RideSnapshot> history) {
        OptionalDouble avg = history.stream()
            .filter(s -> s.getBestOption() != null && s.getBestOption().getPrice() != null)
            .mapToDouble(s -> s.getBestOption().getPrice())
            .average();
        return avg.orElse(0);
    }

    // ─── Helpers ────────────────────────────────────────────────────────────

    private AlertDecision noAlert(RideSnapshot snapshot, String reason) {
        return AlertDecision.builder()
            .shouldAlert(false)
            .alertType(AlertType.INFO)
            .message(reason)
            .snapshot(snapshot)
            .reasons(List.of(reason))
            .decidedAt(LocalDateTime.now())
            .build();
    }

    private String buildMessage(RidePrice best, AlertType type, List<String> reasons) {
        return String.format(
            "[%s] %s — $%.2f via %s (%s, ~%d min) | %s",
            type,
            reasons.get(0),
            best.getPrice() != null ? best.getPrice() : 0.0,
            best.getPlatform(),
            best.getRideType(),
            best.getEtaMinutes() >= 0 ? best.getEtaMinutes() : 0,
            String.join("; ", reasons)
        );
    }
}
