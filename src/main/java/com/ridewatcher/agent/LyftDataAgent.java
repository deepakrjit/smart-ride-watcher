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
 * Scrapes Lyft's ride-estimate page using Playwright.
 *
 * Shares the "scraper" Resilience4j instance with UberDataAgent —
 * if one platform is blocked, both are likely blocked (same IP).
 *
 * Surge detection: Lyft uses an additive "Prime Time" percentage (+25%)
 * rather than a multiplier; this is converted to a multiplier (1.25×) for
 * consistency with the Uber format.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LyftDataAgent implements DataCollectionAgent {

    private static final int PAGE_TIMEOUT = 30_000;
    private static final int ACTION_DELAY = 1_500;

    private static final Pattern PRICE_PATTERN = Pattern.compile("\\$(\\d{1,3}(?:[,.]\\d{1,3})*)");
    private static final Pattern RANGE_PATTERN = Pattern.compile("\\$(\\d+)[–\\-]\\$(\\d+)");
    private static final Pattern ETA_PATTERN   = Pattern.compile("~?(\\d+)\\s*min");
    private static final Pattern PRIME_PATTERN = Pattern.compile("\\+(\\d+)%");

    private final PlaywrightManager playwrightManager;
    private final AppConfig appConfig;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    @Override
    public String getPlatformName() { return "LYFT"; }

    @Override
    public boolean isAvailable() {
        return circuitBreakerRegistry.circuitBreaker("scraper").getState()
            != io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN;
    }

    @Override
    @CircuitBreaker(name = "scraper", fallbackMethod = "fetchPricesFallback")
    @Retry(name = "scraper", fallbackMethod = "fetchPricesFallback")
    public List<RidePrice> fetchPrices(String pickup, String drop) {
        if (appConfig.isMockMode()) {
            log.debug("[LYFT] Mock mode — generating synthetic prices");
            return generateMockPrices();
        }
        log.info("[LYFT] Fetching prices (circuit={})",
            circuitBreakerRegistry.circuitBreaker("scraper").getState());
        return scrapeLyft(pickup, drop);
    }

    // Package-private — Resilience4j resolves fallbacks via reflection; private fails at runtime
    List<RidePrice> fetchPricesFallback(String pickup, String drop, Throwable t) {
        log.error("[LYFT] fetchPrices fallback triggered ({}): {}",
            t.getClass().getSimpleName(), t.getMessage());
        return List.of(RidePrice.unavailable("LYFT", "Scraper unavailable: " + t.getMessage()));
    }

    // ─── Core Scraping Logic ────────────────────────────────────────────────

    private List<RidePrice> scrapeLyft(String pickup, String drop) {
        try {
            List<RidePrice> prices = new ArrayList<>();

            try (BrowserContext ctx = playwrightManager.newContext()) {
                ctx.addInitScript(
                    "Object.defineProperty(navigator, 'webdriver', {get: () => undefined})"
                );

                Page page = ctx.newPage();
                page.setDefaultTimeout(PAGE_TIMEOUT);

                log.debug("[LYFT] Navigating to Lyft estimate page...");
                page.navigate("https://www.lyft.com/rider/trips/estimate");
                page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
                sleep(ACTION_DELAY);

                fillField(page, pickup,
                    "input[placeholder*='Pickup'], input[placeholder*='pickup'], " +
                    "[data-testid='LocationInput-pickup'] input");
                sleep(ACTION_DELAY);

                fillField(page, drop,
                    "input[placeholder*='Destination'], input[placeholder*='destination'], " +
                    "[data-testid='LocationInput-destination'] input");
                sleep(ACTION_DELAY);

                clickButton(page,
                    "button[data-testid='submit'], " +
                    "button:has-text('Get a quote'), " +
                    "button:has-text('See prices')");
                sleep(ACTION_DELAY * 2);

                boolean loaded = waitFor(page,
                    "[data-testid='RideTypeList'], " +
                    "[class*='RideTypeListItem'], " +
                    "[class*='ride-type']");

                if (!loaded) {
                    throwIfBlocker(page);
                    throw new ScraperException("LYFT: Ride cards did not load — possible selector change");
                }

                prices.addAll(extractCards(page));
            }

            if (prices.isEmpty()) {
                throw new ScraperException("LYFT: No ride options extracted from page");
            }

            log.info("[LYFT] Extracted {} ride options", prices.size());
            return prices;

        } catch (ScraperException e) {
            throw e;  // pass through unwrapped (non-retryable CaptchaBlockedException included)
        } catch (Exception e) {
            throw new ScraperException("LYFT scrape failed: " + e.getMessage(), e);
        }
    }

    private void fillField(Page page, String address, String selector) {
        for (String sel : selector.split(",")) {
            try {
                ElementHandle input = page.querySelector(sel.trim());
                if (input != null) {
                    input.click();
                    input.fill("");
                    input.type(address, new ElementHandle.TypeOptions().setDelay(80));
                    sleep(1200);

                    ElementHandle suggestion = page.querySelector(
                        "[data-testid='AutocompleteResult']:first-child, " +
                        "[class*='autocomplete'] li:first-child, " +
                        "[role='option']:first-child"
                    );
                    if (suggestion != null) suggestion.click();
                    else input.press("Enter");
                    return;
                }
            } catch (Exception e) {
                log.trace("[LYFT] Selector '{}' failed: {}", sel.trim(), e.getMessage());
            }
        }
        log.warn("[LYFT] Address field not found for input: {}", address);
    }

    private void clickButton(Page page, String selector) {
        for (String sel : selector.split(",")) {
            try {
                ElementHandle btn = page.querySelector(sel.trim());
                if (btn != null) { btn.click(); return; }
            } catch (Exception ignored) {}
        }
        log.debug("[LYFT] Submit button not found — may auto-calculate");
    }

    private boolean waitFor(Page page, String selector) {
        try {
            page.waitForSelector(selector,
                new Page.WaitForSelectorOptions().setTimeout(PAGE_TIMEOUT));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private List<RidePrice> extractCards(Page page) {
        List<RidePrice> results = new ArrayList<>();
        List<ElementHandle> cards = page.querySelectorAll(
            "[data-testid='RideTypeListItem'], " +
            "[class*='RideTypeListItem'], " +
            "[class*='ride-type-item']"
        );
        for (ElementHandle card : cards) {
            try { results.add(parseCard(card)); }
            catch (Exception e) { log.debug("[LYFT] Skipping unparseable card: {}", e.getMessage()); }
        }
        return results;
    }

    private RidePrice parseCard(ElementHandle card) {
        String name      = text(card, "[data-testid='RideTypeName'], [class*='Name'], h3, h4");
        String price     = text(card, "[data-testid='Price'], [class*='Price'], [class*='price']");
        String eta       = text(card, "[data-testid='Eta'], [class*='Eta'], [class*='eta']");
        boolean surge    = card.querySelector(
            "[data-testid='PrimeTimeBadge'], [class*='primeTime'], [class*='PrimeTime']") != null;
        String primeText = surge ? text(card, "[class*='primeTime'], [class*='PrimeTime']") : null;

        double parsedPrice = parsePrice(price);
        int    parsedEta   = parseEta(eta);
        Double surgeMult   = primeText != null ? parsePrimeTime(primeText) : null;

        return RidePrice.builder()
            .platform("LYFT")
            .rideType(name != null ? name : "Lyft Standard")
            .price(parsedPrice > 0 ? parsedPrice : null)
            .priceDisplay(price)
            .etaMinutes(parsedEta)
            .surgeActive(surge)
            .surgeMultiplier(surgeMult)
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

    private Double parsePrimeTime(String raw) {
        if (raw == null) return null;
        Matcher m = PRIME_PATTERN.matcher(raw);
        if (m.find()) {
            double pct = Double.parseDouble(m.group(1));
            return round(1.0 + pct / 100.0);
        }
        return null;
    }

    private void throwIfBlocker(Page page) {
        String body = page.content().toLowerCase();
        if (body.contains("captcha") || body.contains("sign in")) {
            log.warn("[LYFT] Auth/CAPTCHA wall detected");
            throw new CaptchaBlockedException("LYFT");
        }
        if (body.contains("unavailable")) {
            log.warn("[LYFT] Service unavailable page detected");
        }
    }

    // ─── Mock Data Generator ────────────────────────────────────────────────

    private List<RidePrice> generateMockPrices() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        double base   = 12.0 + r.nextDouble(9.0);
        boolean surge = r.nextDouble() < 0.2;
        double mult   = surge ? 1.25 + r.nextDouble(0.5) : 1.0;
        return List.of(
            buildMock("Lyft Standard", base,        surge, mult, r.nextInt(2, 7)),
            buildMock("Lyft XL",       base + 5.0,  surge, mult, r.nextInt(5, 12)),
            buildMock("Lyft Lux",      base + 12.0, surge, mult, r.nextInt(6, 14))
        );
    }

    private RidePrice buildMock(String type, double base, boolean surge, double mult, int eta) {
        double final_ = round(base * mult);
        return RidePrice.builder()
            .platform("LYFT").rideType(type)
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
