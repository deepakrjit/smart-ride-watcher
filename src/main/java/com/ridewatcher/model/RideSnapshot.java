package com.ridewatcher.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One complete price-check cycle — contains all Uber and Lyft options
 * fetched at a single point in time.
 */
@Data
@Builder
public class RideSnapshot {

    private String id;               // UUID assigned by PriceNormalizer
    private String pickupAddress;
    private String dropAddress;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime timestamp;

    private List<RidePrice> uberPrices;
    private List<RidePrice> lyftPrices;

    /** The single cheapest available option across both platforms. */
    private RidePrice bestOption;

    /** True when at least one platform returned a valid price. */
    private boolean anyAvailable;

    /** Average price of all available options in this snapshot. */
    private Double averagePrice;
}
