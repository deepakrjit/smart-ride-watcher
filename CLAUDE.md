# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Commands

```bash
# Run all tests
mvn test

# Run a single test class
mvn test -Dtest=DecisionAgentTest
mvn test -Dtest=MemoryServiceTest#returnsHistoricalLowest

# Build fat JAR (skips Playwright browser download — use for iteration)
mvn package -DskipTests -Dexec.skip=true

# Build fat JAR with full pipeline (downloads Chromium if missing)
mvn package -DskipTests

# Run locally (mock mode — no browser required)
MOCK_MODE=true mvn spring-boot:run

# Run with real Playwright scraping
MOCK_MODE=false mvn spring-boot:run

# Install Playwright Chromium manually
mvn exec:java -Dexec.mainClass="com.microsoft.playwright.CLI" -Dexec.args="install chromium"

# Docker
docker-compose up --build
```

## Architecture

One monitoring cycle (`PriceMonitorService.runCycle`) flows in a straight line:

```
RideWatcherScheduler (cron every 2 min, weekdays only)
  └─► PriceMonitorService.runCycle()
        ├─► UberDataAgent.fetchPrices()   ──┐  [Resilience4j: @CircuitBreaker + @Retry]
        ├─► LyftDataAgent.fetchPrices()   ──┤  List<RidePrice>
        ├─► PriceNormalizer.normalize()   ──► RideSnapshot (best option, avg price)
        ├─► MemoryService.save()          — rolling ConcurrentLinkedDeque (max 20)
        ├─► DecisionAgent.evaluate()      — rules engine → AlertDecision
        └─► NotificationService.send()    — console + email + Slack + SMS
```

**Scheduler guard:** The cron fires every 2 minutes on MON–FRI, but `RideWatcherScheduler` also checks at runtime that `LocalTime.now()` is within `[startTime, endTime]` (default 07:50–08:10). This is how a narrow time window is enforced without complex cron expressions.

**Adding a new platform:** Implement `DataCollectionAgent` and annotate with `@Component`. Spring auto-discovers it and injects it into `PriceMonitorService`'s `List<DataCollectionAgent>`. No other changes needed.

**Mock mode:** When `ride-watcher.mock-mode=true` (the default), both agents skip Playwright entirely and return randomized realistic prices. This is the only safe way to run tests or develop without Chromium installed. The `@Scheduled` cron and full decision pipeline still execute normally.

**Memory layout:** `MemoryService` wraps a `ConcurrentLinkedDeque` (head = newest). `getHistory(n)` skips index 0 (the snapshot just saved) and returns the prior n entries — this is the "history" passed to `DecisionAgent`. The in-memory store can be replaced with Redis by swapping `MemoryService` internals; all callers use the same interface.

**Decision rules** (`DecisionAgent`):
- `BELOW_THRESHOLD` and `HISTORICAL_LOW` increment a `positive` counter.
- `SURGE_DETECTED` fires informational only (does not increment `positive`).
- `SURGE_CLEARED` fires and increments `positive`.
- When `positive >= 2`, type is promoted to `BEST_DEAL`.
- `SURGE_DETECTED` requires ≥ 3 history snapshots. `HISTORICAL_LOW` requires ≥ 1.

**Fault tolerance** (`UberDataAgent`, `LyftDataAgent`):
- `@CircuitBreaker` (outer) wraps `@Retry` (inner) — annotation order is intentional. The circuit breaker counts the final outcome of all retry attempts, not each individual attempt.
- Both agents share the `"scraper"` Resilience4j instance: if one platform is blocked, the same IP likely blocks the other too.
- Exception hierarchy: `ScraperException` (retryable) and `CaptchaBlockedException extends ScraperException` (non-retryable, in Resilience4j `ignore-exceptions`). `CaptchaBlockedException` must be re-thrown unwrapped; wrapping it in another `ScraperException` makes it retry-eligible, wasting the backoff budget.
- Fallback methods are package-private (not `private`) — Resilience4j resolves them via reflection; `private` causes `FallbackMethodNotFoundException` at runtime.
- `isAvailable()` checks `CircuitBreaker.State.OPEN` via `CircuitBreakerRegistry` (injected, not `@Autowired` field) to let the scheduler skip gracefully when the circuit is open.

**Security** (`ApiKeyAuthFilter`, `SecurityConfig`):
- All REST endpoints require `X-API-Key: <value>` header. `ApiKeyAuthFilter extends OncePerRequestFilter` validates the header against `appConfig.getApiKey()`.
- Fail-secure: if `API_KEY` env var is not set (empty string), all requests are rejected with 401.
- `ApiKeyAuthFilter` is NOT annotated `@Component` — it is instantiated manually inside `SecurityConfig.filterChain()`. `@Component` would cause double-registration (Spring auto-scan + explicit `addFilterBefore`), executing the filter twice per request.
- Sessions are stateless (`SessionCreationPolicy.STATELESS`). Spring Security's default security headers (X-Frame-Options, X-Content-Type-Options, X-XSS-Protection) are applied automatically.

**Mail failsafe:** `MailConfig` provides a no-op `JavaMailSender` bean via `@ConditionalOnMissingBean`. This prevents Spring Boot startup failure when no SMTP host is configured. When real credentials are set (`MAIL_USERNAME` / `MAIL_PASSWORD`), Spring Boot's auto-configured sender takes precedence.

**Twilio/SMS:** `NotificationService` calls `Twilio.init(sid, token)` once in `@PostConstruct` (never per-send — it sets a static singleton and is not safe to call repeatedly in a multi-threaded context). SMS body is formatted to ≤160 chars.

**Playwright lifecycle:** `PlaywrightManager` holds a single `Playwright` + `Browser` instance across the application lifetime (implements `DisposableBean`). Each scrape invocation calls `newContext()` to get an isolated `BrowserContext` (own cookies/storage), opened in a try-with-resources so it closes after each run. If Chromium fails to launch at startup, `mock-mode` is automatically enabled.

## Key Configuration

All tunables live in `application.yml` under the `ride-watcher:` prefix and are overridable via environment variables. `AppConfig` is `@Validated` — blank addresses or invalid numeric bounds cause a hard startup failure.

| Env var | Default | Purpose |
|---|---|---|
| `PICKUP_ADDRESS` | placeholder SF address | Home address |
| `DROP_ADDRESS` | placeholder SF address | Office address |
| `PRICE_THRESHOLD` | `20.0` | Alert when best price < this (USD) |
| `MOCK_MODE` | `true` | Skip real scraping |
| `HEADLESS` | `true` | Set `false` to watch the browser (debug) |
| `API_KEY` | *(empty — required)* | Must be set; all endpoints reject without it |
| `EMAIL_ENABLED` | `false` | Enable email alerts |
| `SLACK_ENABLED` | `false` | Enable Slack webhook alerts |
| `SLACK_WEBHOOK_URL` | *(empty)* | Slack incoming webhook URL |
| `SMS_ENABLED` | `false` | Enable Twilio SMS alerts |
| `SMS_TO` | *(empty)* | Recipient phone number (E.164 format) |
| `TWILIO_ACCOUNT_SID` | *(empty)* | Twilio account SID |
| `TWILIO_AUTH_TOKEN` | *(empty)* | Twilio auth token |
| `TWILIO_FROM_NUMBER` | *(empty)* | Twilio sender number (E.164 format) |

## REST Endpoints

All endpoints require `X-API-Key: <your-key>` header (set `API_KEY` env var).

| Method | Path | Notes |
|---|---|---|
| `GET` | `/api/prices/history` | All stored snapshots, newest first |
| `GET` | `/api/prices/latest` | Most recent snapshot |
| `GET` | `/api/prices/stats` | Rolling average + historical low |
| `POST` | `/api/prices/trigger` | Run a cycle now (rate-limited: 5/min → 429) |
| `DELETE` | `/api/prices/history` | Clear stored history |

## Scraper Notes

Both agents (`UberDataAgent`, `LyftDataAgent`) use `data-testid` attribute selectors with class-name fallbacks. Selectors are fragile and may break when Uber/Lyft redeploy their SPAs. When they do:

1. Set `headless-browser: false` in `application.yml` to watch the browser.
2. Trigger a cycle via `POST /api/prices/trigger`.
3. Inspect the live DOM in the visible browser window, update the selector strings in the relevant agent, and re-run.

Both agents mask `navigator.webdriver`, use a realistic Chrome user agent, and add human-paced typing delays. Captcha and login walls are detected and logged as warnings; the cycle continues with `available=false` entries so the rest of the pipeline is unaffected.
