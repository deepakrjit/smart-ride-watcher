package com.ridewatcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ridewatcher.config.AppConfig;
import com.ridewatcher.model.AlertDecision;
import com.ridewatcher.model.RidePrice;
import com.twilio.Twilio;
import com.twilio.rest.api.v2010.account.Message;
import com.twilio.type.PhoneNumber;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Dispatches alert notifications through one or more channels.
 *
 * Channels:
 *  1. Console (always active) — structured log lines
 *  2. Email   — enabled via ride-watcher.notification.email-enabled=true
 *  3. Slack   — enabled via ride-watcher.notification.slack-enabled=true
 *  4. SMS     — enabled via ride-watcher.notification.sms-enabled=true (Twilio)
 *
 * Adding a new channel: add a private sendXxx(AlertDecision) method and
 * call it from send(). All channels must swallow exceptions (log + continue).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final AppConfig      config;
    private final JavaMailSender mailSender;
    private final ObjectMapper   objectMapper;

    /** Initialize Twilio SDK once at startup — Twilio.init() sets a static singleton. */
    @PostConstruct
    private void initTwilio() {
        AppConfig.NotificationConfig nc = config.getNotification();
        if (nc.isSmsEnabled() && !nc.getTwilioAccountSid().isBlank()) {
            Twilio.init(nc.getTwilioAccountSid(), nc.getTwilioAuthToken());
            log.info("[NOTIFY] Twilio SMS initialized (from={}, to={})",
                nc.getTwilioFromNumber(), nc.getSmsTo());
        }
    }

    /** Entry point — called by PriceMonitorService after every decision. */
    public void send(AlertDecision decision) {
        if (!decision.isShouldAlert()) {
            logInfo(decision);
            return;
        }

        logAlert(decision);

        if (config.getNotification().isEmailEnabled()) {
            sendEmail(decision);
        }
        if (config.getNotification().isSlackEnabled()) {
            sendSlack(decision);
        }
        if (config.getNotification().isSmsEnabled()) {
            sendSms(decision);
        }
    }

    // ─── Console (Mandatory) ────────────────────────────────────────────────

    private void logAlert(AlertDecision d) {
        RidePrice ride = d.getRecommendedRide();
        String banner = "=".repeat(60);
        log.info(banner);
        log.info("  *** RIDE ALERT: {} ***", d.getAlertType());
        log.info("  Time     : {}", d.getDecidedAt().format(FMT));
        if (ride != null) {
            log.info("  Best Deal: {} {} — {} (~{} min)",
                ride.getPlatform(), ride.getRideType(),
                ride.getPriceDisplay() != null ? ride.getPriceDisplay() : "$" + ride.getPrice(),
                ride.getEtaMinutes() >= 0 ? ride.getEtaMinutes() : "?");
        }
        d.getReasons().forEach(r -> log.info("  Reason   : {}", r));
        log.info(banner);
    }

    private void logInfo(AlertDecision d) {
        log.info("[MONITOR] {} | bestPrice={} | reasons={}",
            d.getDecidedAt().format(FMT),
            d.getRecommendedRide() != null && d.getRecommendedRide().getPrice() != null
                ? String.format("$%.2f", d.getRecommendedRide().getPrice())
                : "N/A",
            d.getMessage()
        );
    }

    // ─── Email ──────────────────────────────────────────────────────────────

    private void sendEmail(AlertDecision d) {
        try {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setTo(config.getNotification().getEmailTo());
            msg.setSubject(String.format("[RideWatcher] %s — %s",
                d.getAlertType(), formatPrice(d.getRecommendedRide())));
            msg.setText(buildEmailBody(d));
            mailSender.send(msg);
            log.info("[NOTIFY] Email sent to {}", config.getNotification().getEmailTo());
        } catch (Exception e) {
            log.warn("[NOTIFY] Email failed: {}", e.getMessage());
        }
    }

    private String buildEmailBody(AlertDecision d) {
        StringBuilder sb = new StringBuilder();
        sb.append("Ride Price Alert\n================\n\n");
        sb.append("Alert Type : ").append(d.getAlertType()).append("\n");
        sb.append("Time       : ").append(d.getDecidedAt().format(FMT)).append("\n\n");

        RidePrice ride = d.getRecommendedRide();
        if (ride != null) {
            sb.append("Best Deal\n---------\n");
            sb.append("Platform   : ").append(ride.getPlatform()).append("\n");
            sb.append("Ride Type  : ").append(ride.getRideType()).append("\n");
            sb.append("Price      : ").append(formatPrice(ride)).append("\n");
            sb.append("ETA        : ").append(ride.getEtaMinutes() >= 0 ? ride.getEtaMinutes() + " min" : "N/A").append("\n");
            if (ride.isSurgeActive()) {
                sb.append("Surge      : YES (").append(ride.getSurgeMultiplier()).append("x)\n");
            }
        }
        sb.append("\nReasons\n-------\n");
        d.getReasons().forEach(r -> sb.append("• ").append(r).append("\n"));
        return sb.toString();
    }

    // ─── Slack Webhook ──────────────────────────────────────────────────────

    private void sendSlack(AlertDecision d) {
        String webhookUrl = config.getNotification().getSlackWebhookUrl();
        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.warn("[NOTIFY] Slack enabled but webhook URL not configured");
            return;
        }
        try (CloseableHttpClient http = HttpClients.createDefault()) {
            String payload = objectMapper.writeValueAsString(Map.of(
                "text", buildSlackMessage(d)
            ));
            HttpPost post = new HttpPost(webhookUrl);
            post.setEntity(new StringEntity(payload, ContentType.APPLICATION_JSON));
            http.execute(post, response -> {
                log.info("[NOTIFY] Slack response: {}", response.getCode());
                return null;
            });
        } catch (Exception e) {
            log.warn("[NOTIFY] Slack failed: {}", e.getMessage());
        }
    }

    private String buildSlackMessage(AlertDecision d) {
        RidePrice ride = d.getRecommendedRide();
        return String.format(
            ":taxi: *Ride Alert: %s*\n>%s\n>Best deal: *%s %s — %s* (~%d min)\n>Pickup: %s",
            d.getAlertType(),
            String.join("\n>", d.getReasons()),
            ride != null ? ride.getPlatform() : "N/A",
            ride != null ? ride.getRideType() : "",
            formatPrice(ride),
            ride != null && ride.getEtaMinutes() >= 0 ? ride.getEtaMinutes() : 0,
            d.getSnapshot() != null ? d.getSnapshot().getPickupAddress() : ""
        );
    }

    // ─── SMS via Twilio ─────────────────────────────────────────────────────

    private void sendSms(AlertDecision d) {
        AppConfig.NotificationConfig nc = config.getNotification();
        if (nc.getTwilioAccountSid().isBlank() || nc.getTwilioFromNumber().isBlank() || nc.getSmsTo().isBlank()) {
            log.warn("[NOTIFY] SMS enabled but Twilio credentials/numbers not fully configured");
            return;
        }
        try {
            Message.creator(
                new PhoneNumber(nc.getSmsTo()),
                new PhoneNumber(nc.getTwilioFromNumber()),
                buildSmsMessage(d)
            ).create();
            log.info("[NOTIFY] SMS sent to {}", nc.getSmsTo());
        } catch (Exception e) {
            log.warn("[NOTIFY] SMS failed: {}", e.getMessage());
        }
    }

    /** Builds a ≤160-character SMS body to stay within a single message segment. */
    private String buildSmsMessage(AlertDecision d) {
        RidePrice ride = d.getRecommendedRide();
        String msg = String.format("RideAlert: %s | %s | %s %s | ETA %s min",
            d.getAlertType(),
            formatPrice(ride),
            ride != null ? ride.getPlatform() : "N/A",
            ride != null ? ride.getRideType() : "",
            ride != null && ride.getEtaMinutes() >= 0 ? ride.getEtaMinutes() : "?"
        );
        return msg.length() > 160 ? msg.substring(0, 157) + "..." : msg;
    }

    // ─── Helpers ────────────────────────────────────────────────────────────

    private String formatPrice(RidePrice ride) {
        if (ride == null) return "N/A";
        if (ride.getPriceDisplay() != null) return ride.getPriceDisplay();
        return ride.getPrice() != null ? String.format("$%.2f", ride.getPrice()) : "N/A";
    }
}
