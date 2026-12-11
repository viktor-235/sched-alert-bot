package com.github.viktor235.schedalertbot.calendar;

/**
 * Result of one {@link CalendarPublisher#publish()} call
 */
public enum PublishOutcome {

    /**
     * Nothing to do: publishing disabled, no local file, content unchanged or already published, or postponed by the interval
     */
    SKIPPED,
    /**
     * The repository holds the local content after a commit attempt
     */
    PUBLISHED,
    /**
     * The local file could not be read or GitHub failed; retried after the interval
     */
    FAILED
}
