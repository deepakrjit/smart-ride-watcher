package com.ridewatcher.agent;

import com.ridewatcher.model.RidePrice;

import java.util.List;

/**
 * Contract for any platform-specific ride-price scraper.
 * Add new platforms (e.g. Via, Curb) by implementing this interface
 * and annotating the class with @Component.
 */
public interface DataCollectionAgent {

    /** Human-readable platform name returned in every RidePrice object. */
    String getPlatformName();

    /**
     * Fetch all available ride options for the given route.
     * Implementations must never throw — return unavailable() RidePrice entries on error.
     */
    List<RidePrice> fetchPrices(String pickupAddress, String dropAddress);

    /** Quick health check — allows the scheduler to skip a down agent gracefully. */
    boolean isAvailable();
}
