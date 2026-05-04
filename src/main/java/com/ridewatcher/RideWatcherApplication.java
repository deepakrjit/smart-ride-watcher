package com.ridewatcher;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@Slf4j
@SpringBootApplication
@EnableScheduling
public class RideWatcherApplication {

    public static void main(String[] args) {
        log.info("=======================================================");
        log.info("  Smart Ride Price Watcher — Starting up");
        log.info("=======================================================");
        SpringApplication.run(RideWatcherApplication.class, args);
    }
}
