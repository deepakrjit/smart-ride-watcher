package com.ridewatcher.normalizer;

import com.ridewatcher.model.RidePrice;
import com.ridewatcher.model.RideSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Converts raw RidePrice lists from both agents into a clean, structured
 * RideSnapshot — the canonical unit of storage and decision-making.
 */
@Slf4j
@Component
public class PriceNormalizer {

    /**
     * Merge Uber and Lyft results into a single snapshot.
     */
    public RideSnapshot normalize(
        String pickup,
        String drop,
        List<RidePrice> uberPrices,
        List<RidePrice> lyftPrices
    ) {
        List<RidePrice> uberFiltered = filterAvailable(uberPrices);
        List<RidePrice> lyftFiltered = filterAvailable(lyftPrices);

        RidePrice best   = findCheapest(uberFiltered, lyftFiltered);
        boolean anyAvail = best != null;
        Double  avgPrice = computeAverage(uberFiltered, lyftFiltered);

        RideSnapshot snapshot = RideSnapshot.builder()
            .id(UUID.randomUUID().toString())
            .timestamp(LocalDateTime.now())
            .pickupAddress(pickup)
            .dropAddress(drop)
            .uberPrices(uberPrices)
            .lyftPrices(lyftPrices)
            .bestOption(best)
            .anyAvailable(anyAvail)
            .averagePrice(avgPrice)
            .build();

        log.debug("[NORMALIZER] Snapshot {} — best={} anyAvail={}",
            snapshot.getId().substring(0, 8),
            best != null ? String.format("$%.2f via %s", best.getPrice(), best.getPlatform()) : "none",
            anyAvail
        );

        return snapshot;
    }

    private List<RidePrice> filterAvailable(List<RidePrice> prices) {
        if (prices == null) return List.of();
        return prices.stream()
            .filter(p -> p.isAvailable() && p.getPrice() != null && p.getPrice() > 0)
            .toList();
    }

    private RidePrice findCheapest(List<RidePrice> uber, List<RidePrice> lyft) {
        return Stream.concat(uber.stream(), lyft.stream())
            .min(Comparator.comparingDouble(RidePrice::getPrice))
            .orElse(null);
    }

    private Double computeAverage(List<RidePrice> uber, List<RidePrice> lyft) {
        double[] all = Stream.concat(uber.stream(), lyft.stream())
            .mapToDouble(RidePrice::getPrice)
            .toArray();
        if (all.length == 0) return null;
        double sum = 0;
        for (double v : all) sum += v;
        return Math.round((sum / all.length) * 100.0) / 100.0;
    }
}
