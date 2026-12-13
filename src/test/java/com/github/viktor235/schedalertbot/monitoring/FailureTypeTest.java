package com.github.viktor235.schedalertbot.monitoring;

import com.github.viktor235.schedalertbot.web.ScraperException;
import org.jsoup.HttpStatusException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class FailureTypeTest {

    private static final String URL = "https://stopgame.ru/live_schedule";

    @ParameterizedTest
    @ValueSource(ints = {403, 429, 503})
    void of_whenBlockingStatus_thenBlocked(int status) {
        assertThat(FailureType.of(scraped(new HttpStatusException("HTTP error fetching URL", status, URL))))
                .isEqualTo(FailureType.BLOCKED);
    }

    @Test
    void of_whenOtherStatus_thenNetwork() {
        assertThat(FailureType.of(scraped(new HttpStatusException("HTTP error fetching URL", 404, URL))))
                .isEqualTo(FailureType.NETWORK);
    }

    @Test
    void of_whenTimeout_thenNetwork() {
        assertThat(FailureType.of(scraped(new SocketTimeoutException("Read timed out"))))
                .isEqualTo(FailureType.NETWORK);
    }

    @Test
    void of_whenScrapingFails_thenBrokenPage() {
        assertThat(FailureType.of(new ScraperException("Error while extracting by XPath")))
                .isEqualTo(FailureType.BROKEN_PAGE);
    }

    @Test
    void of_whenOtherError_thenInternal() {
        assertThat(FailureType.of(new RuntimeException("Mongo unavailable")))
                .isEqualTo(FailureType.INTERNAL);
    }

    @Test
    void label_thenLowerCase() {
        assertThat(FailureType.BROKEN_PAGE.label()).isEqualTo("broken_page");
    }

    /**
     * Wraps an I/O error the way {@code XpathScraper.parseDocument} and {@code parsePage} do
     */
    private static ScraperException scraped(IOException e) {
        ScraperException accessError = new ScraperException("Error while accessing document: " + e.getMessage(), e);
        return new ScraperException("Error while parsing page: " + accessError.getMessage(), accessError);
    }
}
