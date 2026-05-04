package com.ridewatcher.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** A single ride option fetched from one platform. */
@Data
@Builder
public class RidePrice {

    private String platform;          // "UBER" | "LYFT"
    private String rideType;          // "UberX", "Lyft Standard", "UberComfort", etc.
    private Double price;             // Numeric USD value; null when unavailable
    private String priceDisplay;      // Raw string as shown on site, e.g. "$18.50" or "$16–$22"
    private Integer etaMinutes;       // Pickup ETA; -1 if unknown
    private boolean surgeActive;
    private Double surgeMultiplier;   // e.g. 1.8 for 1.8x surge; null when no surge
    private boolean available;        // false when scrape failed for this option
    private String errorMessage;      // populated only when available == false

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime fetchedAt;

    /** Convenience factory for a failed fetch. */
    public static RidePrice unavailable(String platform, String error) {
        return RidePrice.builder()
            .platform(platform)
            .available(false)
            .errorMessage(error)
            .fetchedAt(LocalDateTime.now())
            .build();
    }
}
