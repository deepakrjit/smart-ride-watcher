package com.ridewatcher.config;

import com.microsoft.playwright.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Manages the single shared Playwright + Browser instance lifecycle.
 * Agents call newContext() to get an isolated session for each scrape run.
 */
@Slf4j
@Component
public class PlaywrightManager implements DisposableBean {

    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final AppConfig config;
    private Playwright playwright;
    private Browser browser;
    private boolean initialized = false;

    public PlaywrightManager(AppConfig config) {
        this.config = config;
        if (!config.isMockMode()) {
            initBrowser();
        }
    }

    private void initBrowser() {
        try {
            log.info("Initializing Playwright Chromium browser (headless={})...", config.isHeadlessBrowser());
            playwright = Playwright.create();
            browser = playwright.chromium().launch(
                new BrowserType.LaunchOptions()
                    .setHeadless(config.isHeadlessBrowser())
                    .setArgs(List.of(
                        "--no-sandbox",
                        "--disable-setuid-sandbox",
                        "--disable-dev-shm-usage",
                        "--disable-blink-features=AutomationControlled",
                        "--disable-web-security"
                    ))
            );
            initialized = true;
            log.info("Playwright browser ready");
        } catch (Exception e) {
            log.error("Failed to initialize Playwright browser — switching to mock mode: {}", e.getMessage());
            config.setMockMode(true);
        }
    }

    /**
     * Returns a new isolated browser context (own cookies, storage, viewport).
     * Callers must close the returned context when done.
     */
    public BrowserContext newContext() {
        if (!initialized) {
            throw new IllegalStateException("Browser not initialized — check if mock mode is active");
        }
        return browser.newContext(
            new Browser.NewContextOptions()
                .setUserAgent(USER_AGENT)
                .setViewportSize(1280, 900)
                .setLocale("en-US")
                .setTimezoneId("America/Los_Angeles")
                // Prevent navigator.webdriver from being true
                .setJavaScriptEnabled(true)
        );
    }

    public boolean isReady() {
        return initialized;
    }

    @Override
    public void destroy() {
        log.info("Shutting down Playwright...");
        safeClose(browser, "browser");
        safeClose(playwright, "playwright");
    }

    private void safeClose(AutoCloseable c, String name) {
        if (c != null) {
            try { c.close(); } catch (Exception e) {
                log.warn("Error closing {}: {}", name, e.getMessage());
            }
        }
    }
}
