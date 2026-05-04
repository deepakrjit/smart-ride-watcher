package com.ridewatcher.service;

import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryServiceTest {

    private MemoryService service;

    @BeforeEach
    void setUp() {
        AppConfig config = new AppConfig();
        config.setHistorySize(5);
        service = new MemoryService(config);
    }

    @Test
    @DisplayName("Stores snapshots and retrieves them newest-first")
    void storesAndRetrievesNewestFirst() {
        RideSnapshot s1 = snapshot(20.0);
        RideSnapshot s2 = snapshot(18.0);
        RideSnapshot s3 = snapshot(22.0);

        service.save(s1);
        service.save(s2);
        service.save(s3);

        List<RideSnapshot> all = service.getAll();
        assertThat(all).hasSize(3);
        assertThat(all.get(0).getBestOption().getPrice()).isEqualTo(22.0); // newest first
    }

    @Test
    @DisplayName("Evicts oldest when historySize is exceeded")
    void evictsWhenOverCapacity() {
        for (int i = 1; i <= 7; i++) {
            service.save(snapshot(i * 5.0));
        }
        assertThat(service.size()).isEqualTo(5); // capped at historySize
    }

    @Test
    @DisplayName("getHistory excludes the most recent snapshot")
    void historyExcludesMostRecent() {
        service.save(snapshot(25.0));
        service.save(snapshot(23.0)); // this is current
        service.save(snapshot(21.0)); // this becomes latest after save

        List<RideSnapshot> history = service.getHistory(10);
        // "latest" is snapshot with 21.0; history should exclude it
        assertThat(history).hasSize(2);
        assertThat(history.get(0).getBestOption().getPrice()).isEqualTo(23.0);
    }

    @Test
    @DisplayName("Returns historical lowest price")
    void returnsHistoricalLowest() {
        service.save(snapshot(25.0));
        service.save(snapshot(12.0));
        service.save(snapshot(20.0));

        assertThat(service.getHistoricalLowest())
            .isPresent()
            .hasValueSatisfying(p -> assertThat(p.getPrice()).isEqualTo(12.0));
    }

    @Test
    @DisplayName("Calculates correct rolling average")
    void calculatesRollingAverage() {
        service.save(snapshot(10.0));
        service.save(snapshot(20.0));
        service.save(snapshot(30.0));

        assertThat(service.getRollingAverage()).isEqualTo(20.0);
    }

    @Test
    @DisplayName("Returns empty optional when store is empty")
    void emptyOptionalWhenEmpty() {
        assertThat(service.getLatest()).isEmpty();
        assertThat(service.getHistoricalLowest()).isEmpty();
        assertThat(service.getRollingAverage()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("Clear wipes all stored snapshots")
    void clearWipesStore() {
        service.save(snapshot(15.0));
        service.save(snapshot(18.0));
        service.clear();

        assertThat(service.size()).isZero();
        assertThat(service.getAll()).isEmpty();
    }

    // ─── Helper ──────────────────────────────────────────────────────────────

    private RideSnapshot snapshot(double price) {
        RidePrice best = RidePrice.builder()
            .platform("UBER").rideType("UberX")
            .price(price).available(true)
            .fetchedAt(LocalDateTime.now())
            .build();
        return RideSnapshot.builder()
            .id(UUID.randomUUID().toString())
            .timestamp(LocalDateTime.now())
            .pickupAddress("Home").dropAddress("Office")
            .bestOption(best)
            .anyAvailable(true)
            .averagePrice(price)
            .build();
    }
}
