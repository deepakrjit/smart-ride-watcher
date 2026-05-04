package com.ridewatcher.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** The outcome of one DecisionAgent evaluation cycle. */
@Data
@Builder
public class AlertDecision {

    private boolean shouldAlert;
    private AlertType alertType;
    private String message;
    private RidePrice recommendedRide;
    private RideSnapshot snapshot;
    private List<String> reasons;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime decidedAt;

    public enum AlertType {
        BELOW_THRESHOLD,   // price < configured threshold
        HISTORICAL_LOW,    // cheapest price in last N readings
        SURGE_DETECTED,    // price spiked above surge multiplier * average
        SURGE_CLEARED,     // surge dropped back to normal
        BEST_DEAL,         // multiple positive signals combined
        INFO               // informational only — no action needed
    }
}
