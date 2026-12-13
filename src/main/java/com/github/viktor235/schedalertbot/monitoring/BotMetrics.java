package com.github.viktor235.schedalertbot.monitoring;

import com.github.viktor235.schedalertbot.calendar.PublishOutcome;
import com.github.viktor235.schedalertbot.site.stopgame.NotificationType;
import com.github.viktor235.schedalertbot.telegram.TelegramUserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns the bot's own meters: their names, label values and pre-registration.
 * Recording never throws: a metric error is logged and must not affect the caller.
 */
@Component
@Slf4j
public class BotMetrics {

    public static final String SOURCE_RUN = "sched_alert.source.run";
    public static final String SOURCE_LAST_SUCCESS = "sched_alert.source.last_success";
    public static final String SOURCE_EVENTS = "sched_alert.source.events";
    public static final String NOTIFICATIONS = "sched_alert.notifications";
    public static final String TELEGRAM_SENDS = "sched_alert.telegram.sends";
    public static final String TELEGRAM_USERS = "sched_alert.telegram.users";
    public static final String CALENDAR_OPERATIONS = "sched_alert.calendar.operations";
    /**
     * The `.info` suffix makes the Prometheus registry export it as the OpenMetrics info type: sched_alert_build_info
     */
    public static final String BUILD_INFO = "sched_alert.build.info";

    public static final String TAG_SOURCE = "source";
    public static final String TAG_RESULT = "result";
    public static final String TAG_TYPE = "type";
    public static final String TAG_KIND = "kind";
    public static final String TAG_OPERATION = "operation";
    public static final String TAG_VERSION = "version";
    public static final String RESULT_OK = "ok";

    public enum TelegramKind {TEXT, PHOTO}

    private enum CalendarOperation {EXPORT, PUBLISH}

    public enum Outcome {OK, ERROR}

    private final MeterRegistry registry;
    /**
     * Gauge values per source. Micrometer keeps only a weak reference to a gauge's object, so they are held here.
     */
    private final Map<String, AtomicLong> lastSuccessMillis = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> eventsFound = new ConcurrentHashMap<>();

    public BotMetrics(MeterRegistry registry, TelegramUserRepository userRepository) {
        this.registry = registry;
        Gauge.builder(TELEGRAM_USERS, userRepository, TelegramUserRepository::count)
                .description("Registered Telegram users")
                .strongReference(true)
                .register(registry);
        for (TelegramKind kind : TelegramKind.values()) {
            for (Outcome outcome : Outcome.values()) {
                telegramCounter(kind, outcome);
            }
        }
    }

    /**
     * Creates every fixed label combination of a source with value 0,
     * so that an external alert sees the increase from zero
     */
    public void registerSource(String source) {
        runTimer(source, RESULT_OK);
        for (FailureType failure : FailureType.values()) {
            runTimer(source, failure.label());
        }
        for (NotificationType type : NotificationType.values()) {
            if (type != NotificationType.NONE) {
                notificationCounter(source, type);
            }
        }
        for (CalendarOperation operation : CalendarOperation.values()) {
            for (Outcome outcome : Outcome.values()) {
                calendarCounter(source, operation, outcome);
            }
        }
    }

    public void runSucceeded(String source, Duration duration, Instant finishedAt) {
        safely("run", () -> {
            runTimer(source, RESULT_OK).record(duration);
            long millis = finishedAt.toEpochMilli();
            lastSuccessMillis.computeIfAbsent(source, s -> {
                AtomicLong value = new AtomicLong(millis);
                Gauge.builder(SOURCE_LAST_SUCCESS, value, v -> v.get() / 1000.0)
                        .description("Time of the last successful source run, epoch seconds")
                        .baseUnit("seconds")
                        .tag(TAG_SOURCE, s)
                        .register(registry);
                return value;
            }).set(millis);
        });
    }

    public void runFailed(String source, FailureType failure, Duration duration) {
        safely("run", () -> runTimer(source, failure.label()).record(duration));
    }

    /**
     * Number of events on the source page as last scraped
     */
    public void eventsFound(String source, int count) {
        safely("events", () -> eventsFound.computeIfAbsent(source, s -> {
            AtomicLong value = new AtomicLong(count);
            Gauge.builder(SOURCE_EVENTS, value, AtomicLong::doubleValue)
                    .description("Events found on the source page by the last scrape")
                    .tag(TAG_SOURCE, s)
                    .register(registry);
            return value;
        }).set(count));
    }

    /**
     * One notification decided for one event, whatever the number of recipients. {@code NONE} is ignored.
     */
    public void notification(String source, NotificationType type) {
        if (type == NotificationType.NONE) {
            return;
        }
        safely("notification", () -> notificationCounter(source, type).increment());
    }

    public void telegramSend(TelegramKind kind, Outcome outcome) {
        safely("telegram", () -> telegramCounter(kind, outcome).increment());
    }

    /**
     * A calendar file write that succeeded or failed
     */
    public void calendarExport(String source, Outcome outcome) {
        safely("calendar", () -> calendarCounter(source, CalendarOperation.EXPORT, outcome).increment());
    }

    /**
     * A publish attempt: {@code PUBLISHED} is ok, {@code FAILED} an error, {@code SKIPPED} is not counted
     */
    public void calendarPublish(String source, PublishOutcome outcome) {
        Outcome result = switch (outcome) {
            case PUBLISHED -> Outcome.OK;
            case FAILED -> Outcome.ERROR;
            case SKIPPED -> null;
        };
        if (result != null) {
            safely("calendar", () -> calendarCounter(source, CalendarOperation.PUBLISH, result).increment());
        }
    }

    private Timer runTimer(String source, String result) {
        return Timer.builder(SOURCE_RUN)
                .description("Scheduled source runs by result")
                .tag(TAG_SOURCE, source)
                .tag(TAG_RESULT, result)
                .register(registry);
    }

    private Counter notificationCounter(String source, NotificationType type) {
        return Counter.builder(NOTIFICATIONS)
                .description("Event notifications decided, one per event")
                .tag(TAG_SOURCE, source)
                .tag(TAG_TYPE, label(type))
                .register(registry);
    }

    private Counter telegramCounter(TelegramKind kind, Outcome outcome) {
        return Counter.builder(TELEGRAM_SENDS)
                .description("Telegram messages sent, a recipient who blocked the bot is not counted")
                .tag(TAG_KIND, label(kind))
                .tag(TAG_RESULT, label(outcome))
                .register(registry);
    }

    private Counter calendarCounter(String source, CalendarOperation operation, Outcome outcome) {
        return Counter.builder(CALENDAR_OPERATIONS)
                .description("Calendar exports and publish attempts")
                .tag(TAG_SOURCE, source)
                .tag(TAG_OPERATION, label(operation))
                .tag(TAG_RESULT, label(outcome))
                .register(registry);
    }

    public static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static void safely(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("Failed to record {} metric: {}", what, e.toString());
        }
    }
}
