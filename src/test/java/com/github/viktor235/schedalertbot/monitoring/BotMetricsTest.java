package com.github.viktor235.schedalertbot.monitoring;

import com.github.viktor235.schedalertbot.calendar.PublishOutcome;
import com.github.viktor235.schedalertbot.site.stopgame.NotificationType;
import com.github.viktor235.schedalertbot.telegram.TelegramUserRepository;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotMetricsTest {

    private static final String SOURCE = "stopgame";

    private SimpleMeterRegistry registry;
    private TelegramUserRepository userRepository;
    private BotMetrics metrics;

    @BeforeEach
    void setup() {
        registry = new SimpleMeterRegistry();
        userRepository = mock(TelegramUserRepository.class);
        metrics = new BotMetrics(registry, userRepository);
    }

    @Test
    void registerSource_thenEveryFixedCombinationIsZero() {
        metrics.registerSource(SOURCE);

        assertThat(registry.find(BotMetrics.SOURCE_RUN).tag("source", SOURCE).timers())
                .extracting(t -> t.getId().getTag("result"))
                .containsExactlyInAnyOrder("ok", "blocked", "network", "broken_page", "internal");
        assertThat(registry.find(BotMetrics.SOURCE_RUN).timers()).allMatch(t -> t.count() == 0);

        assertThat(registry.find(BotMetrics.NOTIFICATIONS).tag("source", SOURCE).counters())
                .extracting(c -> c.getId().getTag("type"))
                .containsExactlyInAnyOrder("new", "update", "live", "canceled", "returned");

        assertThat(registry.find(BotMetrics.CALENDAR_OPERATIONS).tag("source", SOURCE).counters())
                .extracting(c -> c.getId().getTag("operation") + "/" + c.getId().getTag("result"))
                .containsExactlyInAnyOrder("export/ok", "export/error", "publish/ok", "publish/error");

        assertThat(registry.find(BotMetrics.TELEGRAM_SENDS).counters())
                .extracting(c -> c.getId().getTag("kind") + "/" + c.getId().getTag("result"))
                .containsExactlyInAnyOrder("text/ok", "text/error", "photo/ok", "photo/error");

        assertThat(registry.find(BotMetrics.NOTIFICATIONS).counters()).allMatch(c -> c.count() == 0);
        assertThat(registry.find(BotMetrics.CALENDAR_OPERATIONS).counters()).allMatch(c -> c.count() == 0);
        assertThat(registry.find(BotMetrics.TELEGRAM_SENDS).counters()).allMatch(c -> c.count() == 0);

        assertThat(registry.find(BotMetrics.SOURCE_LAST_SUCCESS).gauge()).isNull();
        assertThat(registry.find(BotMetrics.SOURCE_EVENTS).gauge()).isNull();
    }

    @Test
    void runSucceeded_thenOkAndLastSuccessSet() {
        Instant first = Instant.parse("2025-02-20T00:00:00Z");
        metrics.runSucceeded(SOURCE, Duration.ofSeconds(2), first);
        metrics.runSucceeded(SOURCE, Duration.ofSeconds(3), first.plusSeconds(60));

        Timer ok = registry.get(BotMetrics.SOURCE_RUN).tags("source", SOURCE, "result", "ok").timer();
        assertThat(ok.count()).isEqualTo(2);
        assertThat(ok.totalTime(TimeUnit.SECONDS)).isEqualTo(5);
        assertThat(registry.get(BotMetrics.SOURCE_LAST_SUCCESS).tag("source", SOURCE).gauge().value())
                .isEqualTo(first.getEpochSecond() + 60);
    }

    @Test
    void eventsFound_thenGaugeHoldsLastValue() {
        metrics.eventsFound(SOURCE, 3);
        metrics.eventsFound(SOURCE, 0);

        assertThat(registry.get(BotMetrics.SOURCE_EVENTS).tag("source", SOURCE).gauge().value()).isZero();
    }

    @Test
    void notification_whenNone_thenNotCounted() {
        metrics.notification(SOURCE, NotificationType.NONE);
        metrics.notification(SOURCE, NotificationType.LIVE);

        assertThat(registry.find(BotMetrics.NOTIFICATIONS).counters())
                .extracting(c -> c.getId().getTag("type"))
                .containsExactly("live");
    }

    @Test
    void calendarPublish_thenMappedByOutcome() {
        metrics.registerSource(SOURCE);

        metrics.calendarPublish(SOURCE, PublishOutcome.PUBLISHED);
        metrics.calendarPublish(SOURCE, PublishOutcome.FAILED);
        metrics.calendarPublish(SOURCE, PublishOutcome.FAILED);
        metrics.calendarPublish(SOURCE, PublishOutcome.SKIPPED);

        assertThat(calendar("publish", "ok")).isEqualTo(1);
        assertThat(calendar("publish", "error")).isEqualTo(2);
        assertThat(calendar("export", "ok")).isZero();
        assertThat(calendar("export", "error")).isZero();
    }

    @Test
    void telegramUsers_thenCountFromRepository() {
        when(userRepository.count()).thenReturn(7L);

        assertThat(registry.get(BotMetrics.TELEGRAM_USERS).gauge().value()).isEqualTo(7);
    }

    @Test
    void prometheusNames_thenMatchReadme() {
        PrometheusMeterRegistry prometheus = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        BotMetrics prometheusMetrics = new BotMetrics(prometheus, userRepository);
        prometheusMetrics.registerSource(SOURCE);
        prometheusMetrics.runSucceeded(SOURCE, Duration.ofSeconds(1), Instant.parse("2025-02-20T00:00:00Z"));
        prometheusMetrics.eventsFound(SOURCE, 3);

        String scrape = prometheus.scrape();

        assertThat(scrape).contains(
                "sched_alert_source_run_seconds_count{result=\"blocked\",source=\"stopgame\"} 0",
                "sched_alert_source_run_seconds_count{result=\"ok\",source=\"stopgame\"} 1",
                "sched_alert_source_run_seconds_sum{",
                "sched_alert_source_run_seconds_max{",
                "sched_alert_source_last_success_seconds{source=\"stopgame\"} 1.7400096E9",
                "sched_alert_source_events{source=\"stopgame\"} 3",
                "sched_alert_notifications_total{source=\"stopgame\",type=\"returned\"} 0",
                "sched_alert_telegram_sends_total{kind=\"photo\",result=\"error\"} 0",
                "sched_alert_calendar_operations_total{operation=\"publish\",result=\"error\",source=\"stopgame\"} 0",
                "sched_alert_telegram_users ");
    }

    @Test
    void record_whenRegistryFails_thenNotThrown() {
        failOnNewMeters(registry);

        metrics.runSucceeded(SOURCE, Duration.ofSeconds(1), Instant.EPOCH);
        metrics.runFailed(SOURCE, FailureType.BLOCKED, Duration.ofSeconds(1));
        metrics.eventsFound(SOURCE, 1);
        metrics.notification(SOURCE, NotificationType.NEW);
        metrics.calendarExport(SOURCE, BotMetrics.Outcome.OK);
        metrics.calendarPublish(SOURCE, PublishOutcome.FAILED);
    }

    private double calendar(String operation, String result) {
        return registry.get(BotMetrics.CALENDAR_OPERATIONS)
                .tags("source", SOURCE, "operation", operation, "result", result)
                .counter().count();
    }

    /**
     * Makes every meter registered from now on fail
     */
    static void failOnNewMeters(MeterRegistry registry) {
        registry.config().meterFilter(new io.micrometer.core.instrument.config.MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                throw new IllegalStateException("registry broken");
            }
        });
    }
}
