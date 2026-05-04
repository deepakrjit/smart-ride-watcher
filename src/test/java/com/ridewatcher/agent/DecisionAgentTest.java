package com.ridewatcher.agent;

import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.AlertDecision;
import com.ridewatcher.model.AlertDecision.AlertType;
import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DecisionAgentTest {

    private DecisionAgent agent;
    private AppConfig     config;

    @BeforeEach
    void setUp() {
        config = new AppConfig();
        config.setPriceThreshold(20.0);
        config.setSurgeDetectionMultiplier(1.5);
        config.setHistorySize(20);
        agent  = new DecisionAgent(config);
    }

    // ─── BELOW_THRESHOLD ────────────────────────────────────────────────────

    @Test
    @DisplayName("Alerts when best price is below threshold")
    void alertsWhenBelowThreshold() {
        RideSnapshot snap = snapshotWithBest(price("UBER", "UberX", 15.00));
        AlertDecision decision = agent.evaluate(snap, List.of());

        assertThat(decision.isShouldAlert()).isTrue();
        assertThat(decision.getAlertType()).isEqualTo(AlertType.BELOW_THRESHOLD);
        assertThat(decision.getReasons()).anyMatch(r -> r.contains("15.00"));
    }

    @Test
    @DisplayName("No alert when price is at threshold")
    void noAlertAtExactThreshold() {
        RideSnapshot snap = snapshotWithBest(price("LYFT", "Lyft Standard", 20.00));
        AlertDecision decision = agent.evaluate(snap, List.of());

        assertThat(decision.isShouldAlert()).isFalse();
    }

    @Test
    @DisplayName("No alert when price is above threshold")
    void noAlertAboveThreshold() {
        RideSnapshot snap = snapshotWithBest(price("UBER", "UberX", 24.00));
        AlertDecision decision = agent.evaluate(snap, List.of());

        assertThat(decision.isShouldAlert()).isFalse();
    }

    // ─── HISTORICAL_LOW ──────────────────────────────────────────────────────

    @Test
    @DisplayName("Alerts when current is historical low")
    void alertsWhenHistoricalLow() {
        List<RideSnapshot> history = List.of(
            snapshotWithBest(price("UBER", "UberX", 25.00)),
            snapshotWithBest(price("UBER", "UberX", 27.00)),
            snapshotWithBest(price("LYFT", "Standard", 23.00))
        );
        RideSnapshot current = snapshotWithBest(price("UBER", "UberX", 22.00));
        AlertDecision decision = agent.evaluate(current, history);

        assertThat(decision.isShouldAlert()).isTrue();
        assertThat(decision.getAlertType()).isEqualTo(AlertType.HISTORICAL_LOW);
    }

    @Test
    @DisplayName("No historical low alert when current is not lowest")
    void noAlertWhenNotHistoricalLow() {
        List<RideSnapshot> history = List.of(
            snapshotWithBest(price("UBER", "UberX", 20.00)),
            snapshotWithBest(price("UBER", "UberX", 19.00))
        );
        RideSnapshot current = snapshotWithBest(price("UBER", "UberX", 24.00));
        AlertDecision decision = agent.evaluate(current, history);

        assertThat(decision.isShouldAlert()).isFalse();
    }

    // ─── SURGE DETECTION ────────────────────────────────────────────────────

    @Test
    @DisplayName("Detects surge when price is 1.5× above rolling average")
    void detectsSurge() {
        // Average will be $20 → surge threshold = $30
        List<RideSnapshot> history = List.of(
            snapshotWithBest(price("UBER", "UberX", 20.00)),
            snapshotWithBest(price("UBER", "UberX", 21.00)),
            snapshotWithBest(price("LYFT", "Standard", 19.00))
        );
        RideSnapshot current = snapshotWithBest(price("UBER", "UberX", 32.00));
        AlertDecision decision = agent.evaluate(current, history);

        assertThat(decision.getAlertType()).isEqualTo(AlertType.SURGE_DETECTED);
    }

    @Test
    @DisplayName("No surge when fewer than 3 history points")
    void noSurgeWithInsufficientHistory() {
        List<RideSnapshot> history = List.of(
            snapshotWithBest(price("UBER", "UberX", 20.00))
        );
        RideSnapshot current = snapshotWithBest(price("UBER", "UberX", 50.00));
        AlertDecision decision = agent.evaluate(current, history);

        assertThat(decision.getAlertType()).isNotEqualTo(AlertType.SURGE_DETECTED);
    }

    // ─── BEST_DEAL (multi-signal) ─────────────────────────────────────────

    @Test
    @DisplayName("BEST_DEAL when below threshold AND historical low")
    void bestDealOnMultipleSignals() {
        List<RideSnapshot> history = List.of(
            snapshotWithBest(price("UBER", "UberX", 25.00)),
            snapshotWithBest(price("UBER", "UberX", 26.00))
        );
        // $14 is below threshold ($20) AND below all history
        RideSnapshot current = snapshotWithBest(price("UBER", "UberX", 14.00));
        AlertDecision decision = agent.evaluate(current, history);

        assertThat(decision.isShouldAlert()).isTrue();
        assertThat(decision.getAlertType()).isEqualTo(AlertType.BEST_DEAL);
        assertThat(decision.getReasons()).hasSizeGreaterThanOrEqualTo(2);
    }

    // ─── NO DATA ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("No alert when no rides available")
    void noAlertWhenNoData() {
        RideSnapshot empty = RideSnapshot.builder()
            .id(UUID.randomUUID().toString())
            .timestamp(LocalDateTime.now())
            .pickupAddress("A")
            .dropAddress("B")
            .uberPrices(List.of())
            .lyftPrices(List.of())
            .anyAvailable(false)
            .build();

        AlertDecision decision = agent.evaluate(empty, List.of());

        assertThat(decision.isShouldAlert()).isFalse();
        assertThat(decision.getAlertType()).isEqualTo(AlertType.INFO);
    }

    // ─── SURGE CLEARED ────────────────────────────────────────────────────

    @Test
    @DisplayName("Alerts when surge was active but has now cleared")
    void alertsWhenSurgeClears() {
        // Most-recent history entry (index 0) had surge at $32
        RidePrice prevSurge = RidePrice.builder()
            .platform("UBER").rideType("UberX")
            .price(32.00).available(true)
            .surgeActive(true).surgeMultiplier(1.8)
            .fetchedAt(LocalDateTime.now().minusMinutes(2))
            .build();

        // Older entry at $18 — ensures current ($20) is NOT the historical low,
        // preventing HISTORICAL_LOW from firing alongside SURGE_CLEARED.
        RidePrice olderNormal = price("UBER", "UberX", 18.00);

        // history is newest-first: prevSurge at [0], olderNormal at [1]
        List<RideSnapshot> history = List.of(
            snapshotWithBest(prevSurge),
            snapshotWithBest(olderNormal)
        );

        RidePrice current = price("UBER", "UberX", 20.00); // no surge, above $18
        RideSnapshot snap = snapshotWithBest(current);

        AlertDecision decision = agent.evaluate(snap, history);

        assertThat(decision.isShouldAlert()).isTrue();
        assertThat(decision.getAlertType()).isEqualTo(AlertType.SURGE_CLEARED);
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private RidePrice price(String platform, String type, double amount) {
        return RidePrice.builder()
            .platform(platform)
            .rideType(type)
            .price(amount)
            .priceDisplay("$" + amount)
            .etaMinutes(5)
            .surgeActive(false)
            .available(true)
            .fetchedAt(LocalDateTime.now())
            .build();
    }

    private RideSnapshot snapshotWithBest(RidePrice best) {
        return RideSnapshot.builder()
            .id(UUID.randomUUID().toString())
            .timestamp(LocalDateTime.now())
            .pickupAddress("Home")
            .dropAddress("Office")
            .uberPrices(List.of())
            .lyftPrices(List.of())
            .bestOption(best)
            .anyAvailable(true)
            .averagePrice(best.getPrice())
            .build();
    }
}
