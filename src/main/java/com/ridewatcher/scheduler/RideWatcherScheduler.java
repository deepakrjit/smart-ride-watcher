package com.ridewatcher.scheduler;

import com.ridewatcher.config.AppConfig;
import com.ridewatcher.service.PriceMonitorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Cron-based scheduler — fires every 2 minutes, 24×7.
 * The time-window and weekday guards live here so the rest of the
 * system remains unaware of scheduling constraints.
 *
 * Cron: "0 0/2 * * * MON-FRI"
 *   = every 2 minutes, on weekdays only (Spring supports day-of-week in cron).
 * The [startTime, endTime] window check is done at runtime because cron
 * cannot express a minute-level range that spans hours.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RideWatcherScheduler {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    private final AppConfig           config;
    private final PriceMonitorService monitorService;

    /**
     * Fires every 2 minutes on weekdays.
     * Spring cron format: second minute hour day month weekday
     */
    @Scheduled(cron = "0 0/2 * * * MON-FRI")
    public void scheduledCheck() {
        LocalTime now = LocalTime.now();

        if (!isWithinTimeWindow(now)) {
            log.debug("[SCHEDULER] Outside monitoring window ({} – {}) — skipping",
                config.getTimeWindow().getStartTime(),
                config.getTimeWindow().getEndTime());
            return;
        }

        log.info("[SCHEDULER] *** Firing at {} (weekday={}) ***",
            now.format(TIME_FMT), LocalDate.now().getDayOfWeek());

        try {
            monitorService.runCycle();
        } catch (Exception e) {
            log.error("[SCHEDULER] Unhandled error in monitoring cycle: {}", e.getMessage(), e);
        }
    }

    /**
     * Convenience method — triggers an immediate cycle regardless of time window.
     * Exposed as a REST endpoint for ad-hoc testing.
     */
    public void triggerNow() {
        log.info("[SCHEDULER] Manual trigger invoked");
        monitorService.runCycle();
    }

    private boolean isWithinTimeWindow(LocalTime now) {
        LocalTime start = LocalTime.parse(config.getTimeWindow().getStartTime(), TIME_FMT);
        LocalTime end   = LocalTime.parse(config.getTimeWindow().getEndTime(),   TIME_FMT);
        return !now.isBefore(start) && !now.isAfter(end);
    }

    private boolean isWeekday(DayOfWeek day) {
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY;
    }
}
