package com.github.viktor235.schedalertbot.monitoring;

import com.github.viktor235.schedalertbot.telegram.TelegramUserRepository;
import com.github.viktor235.schedalertbot.utils.MutableClock;
import com.github.viktor235.schedalertbot.web.ScraperException;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.jsoup.HttpStatusException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SourceRunnerTest {

    private static final String SOURCE = "stopgame";
    private static final Instant NOW = Instant.parse("2025-02-20T00:00:00Z");

    private SimpleMeterRegistry registry;
    private MutableClock clock;
    private SourceRunner runner;

    @BeforeEach
    void setup() {
        registry = new SimpleMeterRegistry();
        clock = new MutableClock(NOW);
        BotMetrics metrics = new BotMetrics(registry, mock(TelegramUserRepository.class));
        metrics.registerSource(SOURCE);
        runner = new SourceRunner(metrics, clock);
    }

    @Test
    void run_whenSucceeds_thenOkWithClockDurationAndLastSuccess() {
        runner.run(SOURCE, () -> clock.advance(Duration.ofSeconds(3)));

        Timer ok = run("ok");
        assertThat(ok.count()).isEqualTo(1);
        assertThat(ok.totalTime(TimeUnit.SECONDS)).isEqualTo(3);
        assertThat(lastSuccess()).isEqualTo(NOW.getEpochSecond() + 3);
    }

    @Test
    void run_whenBlocked_thenRecordedRethrownAndLastSuccessKept() {
        runner.run(SOURCE, () -> {
        });
        RuntimeException error = new ScraperException("Error while accessing document",
                new HttpStatusException("HTTP error fetching URL", 503, "https://stopgame.ru"));
        clock.advance(Duration.ofMinutes(1));

        assertThatThrownBy(() -> runner.run(SOURCE, () -> {
            clock.advance(Duration.ofSeconds(2));
            throw error;
        })).isSameAs(error);

        assertThat(run("blocked").count()).isEqualTo(1);
        assertThat(run("blocked").totalTime(TimeUnit.SECONDS)).isEqualTo(2);
        assertThat(run("ok").count()).isEqualTo(1);
        assertThat(lastSuccess()).isEqualTo(NOW.getEpochSecond());
    }

    @Test
    void run_whenRegistryFails_thenTaskOutcomeUnchanged() {
        SimpleMeterRegistry broken = new SimpleMeterRegistry();
        SourceRunner brokenRunner = new SourceRunner(new BotMetrics(broken, mock(TelegramUserRepository.class)), clock);
        BotMetricsTest.failOnNewMeters(broken);
        AtomicBoolean ran = new AtomicBoolean();
        IllegalStateException error = new IllegalStateException("task failed");

        brokenRunner.run(SOURCE, () -> ran.set(true));
        assertThatThrownBy(() -> brokenRunner.run(SOURCE, () -> {
            throw error;
        })).isSameAs(error);

        assertThat(ran).isTrue();
    }

    private Timer run(String result) {
        return registry.get(BotMetrics.SOURCE_RUN).tags("source", SOURCE, "result", result).timer();
    }

    private double lastSuccess() {
        return registry.get(BotMetrics.SOURCE_LAST_SUCCESS).tag("source", SOURCE).gauge().value();
    }
}
