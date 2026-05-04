package com.ridewatcher.agent;

import com.microsoft.playwright.*;
import com.ridewatcher.config.AppConfig;
import com.ridewatcher.config.PlaywrightManager;
import com.ridewatcher.exception.CaptchaBlockedException;
import com.ridewatcher.exception.ScraperException;
import com.ridewatcher.model.RidePrice;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scrapes Uber's ride-estimate page using Playwright.
 *
 * Resilience4j wraps fetchPrices() with:
 *  - CircuitBreaker (outer): opens after 50% failure rate over 5 calls; recovers after 60s
 *  - Retry (inner): 3 attempts with 2s→4s→8s exponential backoff
 *  - CaptchaBlockedException is non-retryable and bypasses both
 *
 * If selectors break after a site update, set mock-mode=true, inspect the live DOM
 * with headless-browser=false, update selectors, then re-enable real mode.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UberDataAgent implements DataCollectionAgent {

    private static final int PAGE_TIMEOUT = 30_000;
    private static final int ACTION_DELAY = 1_500;

    private static final Pattern PRICE_PATTERN = Pattern.compile("\\$(\\d{1,3}(?:[,.]\\d{1,3})*)");
    private static final Pattern RANGE_PATTERN = Pattern.compile("\\$(\\d+)[–\\-]\\$(\\d+)");
    private static final Pattern ETA_PATTERN   = Pattern.compile("~?(\\d+)\\s*min");
    private static final Pattern SURGE_PATTERN = Pattern.compile("([\\d.]+)[xX]");

    private final PlaywrightManager playwrightManager;
    private final AppConfig appConfig;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    @Override
    public String getPlatformName() { return "UBER"; }

    @Override
    public boolean isAvailable() {
        // Reports false when the circuit is OPEN so the scheduler can skip gracefully
        return circuitBreakerRegistry.circuitBreaker("scraper").getState()
            != io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN;
    }

    /**
     * Annotation order is intentional: @CircuitBreaker (outer) wraps @Retry (inner).
     * This ensures the circuit breaker counts the final outcome of all retries,
     * not each individual attempt.
     */
    @Override
    @CircuitBreaker(name = "scraper", fallbackMethod = "fetchPricesFallback")
    @Retry(name = "scraper", fallbackMethod = "fetchPricesFallback")
    public List<RidePrice> fetchPrices(String pickup, String drop) {
        if (appConfig.isMockMode()) {
            log.debug("[UBER] Mock mode — generating synthetic prices");
            return generateMockPrices();
        }
        log.info("[UBER] Fetching prices (circuit={})",
            circuitBreakerRegistry.circuitBreaker("scraper").getState());
        return scrapeUber(pickup, drop);
    }

    // Package-private — Resilience4j resolves fallbacks via reflection; private fails at runtime
    List<RidePrice> fetchPricesFallback(String pickup, String drop, Throwable t) {
        log.error("[UBER] fetchPrices fallback triggered ({}): {}",
            t.getClass().getSimpleName(), t.getMessage());
        return List.of(RidePrice.unavailable("UBER", "Scraper unavailable: " + t.getMessage()));
    }

    // ─── Core Scraping Logic ────────────────────────────────────────────────

    private List<RidePrice> scrapeUber(String pickup, String drop) {
        try {
            List<RidePrice> prices = new ArrayList<>();

            try (BrowserContext ctx = playwrightManager.newContext()) {
                ctx.addInitScript(
                    "Object.defineProperty(navigator, 'webdriver', {get: () => undefined})"
                );

                Page page = ctx.newPage();
                page.setDefaultTimeout(PAGE_TIMEOUT);

                log.debug("[UBER] Navigating to price estimator...");
                page.navigate("https://www.uber.com/global/en/price-estimate/");
                page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
                sleep(ACTION_DELAY);

                fillAddressField(page, pickup, true);
                sleep(ACTION_DELAY);
                fillAddressField(page, drop, false);
                sleep(ACTION_DELAY);
                clickSeePrice(page);
                sleep(ACTION_DELAY * 2);

                boolean loaded = waitForRideCards(page);
                if (!loaded) {
                    throwIfBlocker(page);  // throws CaptchaBlockedException if wall detected
                    throw new ScraperException("UBER: Ride cards did not load — possible selector change");
                }

                prices.addAll(extractRideCards(page));
            }

            if (prices.isEmpty()) {
                throw new ScraperException("UBER: No ride options extracted from page");
            }

            log.info("[UBER] Extracted {} ride options", prices.size());
            return prices;

        } catch (ScraperException e) {
            throw e;  // CaptchaBlockedException (non-retryable) and ScraperException pass through unwrapped
        } catch (Exception e) {
            throw new ScraperException("UBER scrape failed: " + e.getMessage(), e);
        }
    }

    private void fillAddressField(Page page, String address, boolean isPickup) {
        String selector = isPickup
            ? "input[placeholder*='Pickup'], input[data-testid='pickup-input'], #pickup"
            : "input[placeholder*='Dropoff'], input[placeholder*='Destination'], " +
              "input[data-testid='destination-input'], #destination";

        ElementHandle input = page.querySelector(selector);
        if (input == null) {
            log.warn("[UBER] Could not find {} address field", isPickup ? "pickup" : "drop");
            return;
        }
        input.click();
        input.fill("");
        input.type(address, new ElementHandle.TypeOptions().setDelay(80));
        sleep(1200);

        ElementHandle suggestion = page.querySelector(
            "[data-testid='autocomplete-result']:first-child, " +
            ".css-autocomplete-result:first-child, " +
            "[role='option']:first-child"
        );
        if (suggestion != null) suggestion.click();
        else input.press("Enter");
    }

    private void clickSeePrice(Page page) {
        ElementHandle btn = page.querySelector(
            "button[data-testid='see-prices'], " +
            "button:has-text('See prices'), " +
            "button:has-text('Get a price estimate')"
        );
        if (btn != null) btn.click();
        else log.debug("[UBER] 'See prices' button not found — may have auto-calculated");
    }

    private boolean waitForRideCards(Page page) {
        try {
            page.waitForSelector(
                "[data-testid='product-list'], " +
                "[class*='ProductItem'], " +
                "[data-testid='vehicle-type-card']",
                new Page.WaitForSelectorOptions().setTimeout(PAGE_TIMEOUT)
            );
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private List<RidePrice> extractRideCards(Page page) {
        List<RidePrice> results = new ArrayList<>();
        List<ElementHandle> cards = page.querySelectorAll(
            "[data-testid='product-list'] > *, " +
            "[class*='ProductItem'], " +
            "[data-testid='vehicle-type-card']"
        );
        for (ElementHandle card : cards) {
            try { results.add(parseRideCard(card)); }
            catch (Exception e) { log.debug("[UBER] Skipping unparseable card: {}", e.getMessage()); }
        }
        return results;
    }

    private RidePrice parseRideCard(ElementHandle card) {
        String name      = text(card, "[data-testid='product-name'], [class*='Name'], h5, h4");
        String price     = text(card, "[data-testid='product-price'], [class*='Price'], [class*='price']");
        String eta       = text(card, "[data-testid='eta'], [class*='Eta'], [class*='eta']");
        boolean surge    = card.querySelector("[data-testid='surge'], [class*='surge'], [class*='Surge']") != null;
        String surgeText = surge ? text(card, "[class*='surge'], [class*='Surge']") : null;

        double parsedPrice     = parsePrice(price);
        int    parsedEta       = parseEta(eta);
        Double surgeMultiplier = surgeText != null ? parseSurge(surgeText) : null;

        return RidePrice.builder()
            .platform("UBER")
            .rideType(name != null ? name : "UberX")
            .price(parsedPrice > 0 ? parsedPrice : null)
            .priceDisplay(price)
            .etaMinutes(parsedEta)
            .surgeActive(surge)
            .surgeMultiplier(surgeMultiplier)
            .available(parsedPrice > 0)
            .fetchedAt(LocalDateTime.now())
            .build();
    }

    // ─── Parsing Helpers ────────────────────────────────────────────────────

    private String text(ElementHandle parent, String commaSelectors) {
        for (String sel : commaSelectors.split(",")) {
            try {
                ElementHandle el = parent.querySelector(sel.trim());
                if (el != null) {
                    String t = el.textContent();
                    if (t != null && !t.isBlank()) return t.trim();
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private double parsePrice(String raw) {
        if (raw == null) return 0;
        Matcher rm = RANGE_PATTERN.matcher(raw);
        if (rm.find()) {
            return (Double.parseDouble(rm.group(1)) + Double.parseDouble(rm.group(2))) / 2.0;
        }
        Matcher pm = PRICE_PATTERN.matcher(raw);
        return pm.find() ? Double.parseDouble(pm.group(1).replace(",", "")) : 0;
    }

    private int parseEta(String raw) {
        if (raw == null) return -1;
        Matcher m = ETA_PATTERN.matcher(raw);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private Double parseSurge(String raw) {
        if (raw == null) return null;
        Matcher m = SURGE_PATTERN.matcher(raw);
        return m.find() ? Double.parseDouble(m.group(1)) : null;
    }

    private void throwIfBlocker(Page page) {
        String body = page.content().toLowerCase();
        if (body.contains("captcha") || body.contains("sign in")) {
            log.warn("[UBER] Auth/CAPTCHA wall detected");
            throw new CaptchaBlockedException("UBER");
        }
        if (body.contains("unavailable")) {
            log.warn("[UBER] Service unavailable page detected");
        }
    }

    // ─── Mock Data Generator ────────────────────────────────────────────────

    private List<RidePrice> generateMockPrices() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        double base  = 13.0 + r.nextDouble(8.0);
        boolean surge = r.nextDouble() < 0.2;
        double mult   = surge ? 1.4 + r.nextDouble(0.8) : 1.0;
        return List.of(
            buildMock("UberX",       base,       surge, mult, r.nextInt(2, 7)),
            buildMock("UberComfort", base + 4.0, surge, mult, r.nextInt(5, 12)),
            buildMock("UberXL",      base + 7.0, surge, mult, r.nextInt(4, 10))
        );
    }

    private RidePrice buildMock(String type, double base, boolean surge, double mult, int eta) {
        double final_ = round(base * mult);
        return RidePrice.builder()
            .platform("UBER").rideType(type)
            .price(final_).priceDisplay("$" + String.format("%.2f", final_))
            .etaMinutes(eta).surgeActive(surge)
            .surgeMultiplier(surge ? round(mult) : null)
            .available(true).fetchedAt(LocalDateTime.now())
            .build();
    }

    private double round(double v) { return Math.round(v * 100.0) / 100.0; }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
