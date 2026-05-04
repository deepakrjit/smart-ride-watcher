package com.ridewatcher.exception;

/**
 * Thrown when a CAPTCHA or login wall is detected on a scrape target.
 * Resilience4j ignores this type — retrying cannot solve a CAPTCHA block.
 * Manual intervention (re-authentication or IP rotation) is required.
 */
public class CaptchaBlockedException extends ScraperException {

    public CaptchaBlockedException(String platform) {
        super(platform + ": CAPTCHA or login wall detected — manual intervention required");
    }
}
