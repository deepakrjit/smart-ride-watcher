package com.ridewatcher.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * Central configuration — all values externalized to application.yml.
 * Replace PICKUP_ADDRESS and DROP_ADDRESS with real values before running.
 * Annotated with @Validated so constraint violations cause a hard startup failure.
 */
@Data
@Validated
@Configuration
@ConfigurationProperties(prefix = "ride-watcher")
public class AppConfig {

    /** Full street address for pickup (home) */
    @NotBlank
    private String pickupAddress = "1234 Home Street, San Francisco, CA 94103";

    /** Full street address for drop-off (office) */
    @NotBlank
    private String dropAddress = "5678 Market Street, San Francisco, CA 94105";

    /** Alert when any available ride is below this price (USD) */
    @DecimalMin("0.0")
    private double priceThreshold = 20.0;

    /** How many historical snapshots to retain for trend analysis */
    @Min(1)
    private int historySize = 20;

    /** Multiplier above rolling average that triggers a surge alert */
    private double surgeDetectionMultiplier = 1.5;

    /** When true, all scraping is skipped and realistic random prices are returned */
    private boolean mockMode = false;

    /** Playwright headless flag — set false for debugging to see the browser */
    private boolean headlessBrowser = true;

    /** API key required in X-API-Key header for all REST endpoints */
    private String apiKey = "";

    private TimeWindow timeWindow = new TimeWindow();
    private NotificationConfig notification = new NotificationConfig();

    @Data
    public static class TimeWindow {
        /** 24-hour "HH:mm" — monitoring starts at this time */
        private String startTime = "07:50";
        /** 24-hour "HH:mm" — monitoring ends at this time */
        private String endTime = "08:10";
    }

    @Data
    public static class NotificationConfig {
        // ── Email ──────────────────────────────────────────────────────────
        private boolean emailEnabled = false;
        private String emailTo = "";

        // ── Slack ──────────────────────────────────────────────────────────
        private boolean slackEnabled = false;
        private String slackWebhookUrl = "";

        // ── SMS via Twilio ─────────────────────────────────────────────────
        private boolean smsEnabled = false;
        private String smsTo = "";
        private String twilioAccountSid = "";
        private String twilioAuthToken = "";
        private String twilioFromNumber = "";
    }
}
