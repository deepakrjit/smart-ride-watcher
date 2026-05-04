# Smart Ride Price Watcher

Automated agent that monitors Uber and Lyft prices during your morning commute window and alerts you when it's a good time to book. Runs on a schedule, applies intelligent decision rules, and fires notifications via email, Slack, or SMS.

## What It Does

Every 2 minutes on weekdays between 7:50–8:10 AM, the agent:

1. Scrapes live prices from Uber and Lyft using a real Chromium browser (Playwright)
2. Normalizes results across both platforms to find the best option
3. Applies decision rules — below threshold, historical low, surge detected, surge cleared
4. Fires a notification when the rules say it's worth your attention

Outside the time window, the scheduler is silent. You can also trigger a cycle manually at any time via the REST API.

## Features

- **Multi-platform price scraping** — Uber and Lyft scraped in parallel; each platform is independently available even if the other fails
- **Smart alerting** — four independent decision rules; when multiple fire simultaneously, the alert is promoted to `BEST_DEAL`
- **Four notification channels** — console (always), email (SMTP), Slack (webhook), SMS (Twilio)
- **Fault tolerance** — Resilience4j retry with exponential backoff (2s → 4s → 8s) and circuit breaker (opens after 50% failure rate, recovers after 60s)
- **REST API** — inspect price history, stats, and trigger manual cycles; all endpoints secured with API key auth
- **Rate limiting** — manual trigger endpoint capped at 5 calls/minute
- **Mock mode** — full pipeline runs with randomized synthetic prices; no browser required (default for local dev)
- **Docker ready** — multi-stage build with Playwright Chromium pre-installed

## Architecture

```
RideWatcherScheduler  (cron every 2 min, MON–FRI, 07:50–08:10)
  └─► PriceMonitorService.runCycle()
        ├─► UberDataAgent.fetchPrices()   ──┐  [CB + Retry]
        ├─► LyftDataAgent.fetchPrices()   ──┤  List<RidePrice>
        ├─► PriceNormalizer.normalize()   ──► RideSnapshot
        ├─► MemoryService.save()              rolling window, max 20
        ├─► DecisionAgent.evaluate()          rules → AlertDecision
        └─► NotificationService.send()        console / email / Slack / SMS
```

The REST layer (`PriceHistoryController`) sits alongside the scheduler and reads from the same `MemoryService`. Spring Security intercepts every request and validates the `X-API-Key` header before it reaches any controller.

## Prerequisites

- Java 17+
- Maven 3.9+
- Docker & Docker Compose (for container deployment)
- Chromium (auto-downloaded during Maven build; not needed in mock mode)

## Quick Start

### Local — mock mode (no browser needed)

```bash
# Clone and build
git clone <repo-url>
cd smart-ride-watcher
mvn package -DskipTests -Dexec.skip=true

# Run with mock data
API_KEY=dev-key MOCK_MODE=true mvn spring-boot:run
```

Trigger a cycle and check results:

```bash
curl -X POST -H "X-API-Key: dev-key" http://localhost:8080/api/prices/trigger
curl      -H "X-API-Key: dev-key" http://localhost:8080/api/prices/latest
```

### Docker

```bash
# Copy and edit the compose file with your real addresses and API key
cp docker-compose.yml docker-compose.local.yml

docker-compose -f docker-compose.local.yml up --build
```

## Configuration

All settings live in `application.yml` under `ride-watcher:` and can be overridden with environment variables.

| Environment Variable | Default | Description |
|---|---|---|
| `PICKUP_ADDRESS` | placeholder SF address | Your home / pickup address |
| `DROP_ADDRESS` | placeholder SF address | Your office / drop address |
| `PRICE_THRESHOLD` | `20.0` | Alert when best price falls below this (USD) |
| `MOCK_MODE` | `true` | `false` to enable real browser scraping |
| `HEADLESS` | `true` | `false` to open a visible browser window (debugging) |
| `API_KEY` | *(required)* | All API endpoints reject requests without this |
| `EMAIL_ENABLED` | `false` | Enable email alerts |
| `EMAIL_TO` | *(empty)* | Recipient email address |
| `MAIL_USERNAME` | *(empty)* | SMTP username (Gmail supported out of the box) |
| `MAIL_PASSWORD` | *(empty)* | SMTP password or app password |
| `SLACK_ENABLED` | `false` | Enable Slack webhook alerts |
| `SLACK_WEBHOOK_URL` | *(empty)* | Slack incoming webhook URL |
| `SMS_ENABLED` | `false` | Enable SMS alerts via Twilio |
| `SMS_TO` | *(empty)* | Recipient phone number (E.164 format, e.g. `+14155551234`) |
| `TWILIO_ACCOUNT_SID` | *(empty)* | Twilio account SID |
| `TWILIO_AUTH_TOKEN` | *(empty)* | Twilio auth token |
| `TWILIO_FROM_NUMBER` | *(empty)* | Twilio sender number (E.164 format) |

### Time window

Edit `application.yml` directly (not overridable via env var):

```yaml
ride-watcher:
  time-window:
    start-time: "07:50"
    end-time:   "08:10"
```

## REST API

All endpoints require the `X-API-Key` header. Unauthenticated requests receive `401 {"error":"Unauthorized"}`.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/prices/history` | All stored snapshots, newest first (up to 20) |
| `GET` | `/api/prices/latest` | Most recent snapshot |
| `GET` | `/api/prices/stats` | Rolling average price + historical low |
| `POST` | `/api/prices/trigger` | Run a monitoring cycle immediately (max 5/min) |
| `DELETE` | `/api/prices/history` | Clear all stored history |

**Example — check stats:**

```bash
curl -H "X-API-Key: <your-key>" http://localhost:8080/api/prices/stats
```

```json
{
  "storedSnapshots": 5,
  "rollingAverage": "$18.43",
  "historicalLow": {
    "platform": "LYFT",
    "rideType": "Lyft Standard",
    "price": "$14.75"
  }
}
```

**Rate limiting:** `POST /api/prices/trigger` returns `429 {"error":"Too many requests — maximum 5 manual triggers per minute"}` when exceeded.

## Alert Types

| Type | Meaning |
|---|---|
| `BELOW_THRESHOLD` | Best price is under your configured threshold |
| `HISTORICAL_LOW` | Best price is the lowest seen in the rolling window |
| `SURGE_DETECTED` | Current price exceeds 1.5× the rolling average (informational only) |
| `SURGE_CLEARED` | Previous cycle had surge; this one does not |
| `BEST_DEAL` | Two or more positive signals fired simultaneously |

## Development

```bash
# Run all tests
mvn test

# Run a specific test
mvn test -Dtest=DecisionAgentTest
mvn test -Dtest=MemoryServiceTest#returnsHistoricalLowest

# Build JAR (fast — skips browser download)
mvn package -DskipTests -Dexec.skip=true

# Build JAR with Chromium download
mvn package -DskipTests

# Install Chromium manually
mvn exec:java -Dexec.mainClass="com.microsoft.playwright.CLI" -Dexec.args="install chromium"
```

### Updating scrapers

Uber and Lyft's SPAs change selectors periodically. When scraping breaks:

1. Set `HEADLESS=false` and `MOCK_MODE=false`
2. Trigger a cycle: `POST /api/prices/trigger`
3. Watch the browser, inspect the live DOM
4. Update selector strings in `UberDataAgent` or `LyftDataAgent`

### Adding a new platform

Implement the `DataCollectionAgent` interface and annotate with `@Component`. Spring auto-discovers it and injects it into the monitoring pipeline — no other changes needed.

## Tech Stack

| Layer | Technology |
|---|---|
| Framework | Spring Boot 3.2.5, Java 17 |
| Browser automation | Playwright Java 1.44.0 (Chromium) |
| Fault tolerance | Resilience4j 2.2.0 (retry, circuit breaker, rate limiter) |
| Security | Spring Security (stateless API key filter) |
| SMS | Twilio Java SDK 10.9.2 |
| Build | Maven 3.9, multi-stage Docker build |
| Boilerplate | Lombok |
