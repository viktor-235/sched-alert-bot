package com.github.viktor235.schedalertbot.monitoring;

import com.github.viktor235.schedalertbot.web.ScraperException;
import org.jsoup.HttpStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Class of a failed source run, used as the {@code result} label of the run metric
 */
public enum FailureType {

    /**
     * The site refuses to serve the bot: HTTP 403, 429 or 503
     */
    BLOCKED,
    /**
     * Timeout, connection error or any other HTTP error
     */
    NETWORK,
    /**
     * The page loaded but could not be scraped
     */
    BROKEN_PAGE,
    /**
     * Any other error during the run, e.g. the database is unavailable
     */
    INTERNAL;

    private static final Set<Integer> BLOCKED_STATUSES = Set.of(403, 429, 503);

    /**
     * Classifies an error of a source run by its cause chain
     */
    public static FailureType of(Throwable e) {
        List<Throwable> chain = causeChain(e);
        for (Throwable cause : chain) {
            if (cause instanceof HttpStatusException http) {
                return BLOCKED_STATUSES.contains(http.getStatusCode()) ? BLOCKED : NETWORK;
            }
        }
        if (chain.stream().anyMatch(IOException.class::isInstance)) {
            return NETWORK;
        }
        if (chain.stream().anyMatch(ScraperException.class::isInstance)) {
            return BROKEN_PAGE;
        }
        return INTERNAL;
    }

    /**
     * Label value of the run metric
     */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    private static List<Throwable> causeChain(Throwable e) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = e; cause != null && seen.add(cause); cause = cause.getCause()) {
            chain.add(cause);
        }
        return chain;
    }
}
