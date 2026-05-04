package com.ridewatcher.exception;

/**
 * Base exception for all browser-scraping failures.
 * Resilience4j will retry when this type is thrown.
 */
public class ScraperException extends RuntimeException {

    public ScraperException(String message) {
        super(message);
    }

    public ScraperException(String message, Throwable cause) {
        super(message, cause);
    }
}
