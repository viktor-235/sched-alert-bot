package com.github.viktor235.schedalertbot.monitoring;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Runs a scheduled source task and records its result and duration.
 * A failure is rethrown unchanged, so that the scheduler's error handling stays as it is.
 */
@Component
@RequiredArgsConstructor
public class SourceRunner {

    private final BotMetrics metrics;
    private final Clock clock;

    public void run(String source, Runnable task) {
        Instant start = clock.instant();
        try {
            task.run();
        } catch (RuntimeException | Error e) {
            metrics.runFailed(source, FailureType.of(e), Duration.between(start, clock.instant()));
            throw e;
        }
        Instant end = clock.instant();
        metrics.runSucceeded(source, Duration.between(start, end), end);
    }
}
