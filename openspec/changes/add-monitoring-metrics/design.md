# Design

## Context

- Micrometer with the Prometheus registry and Actuator are already on the classpath; `/actuator/prometheus` is exposed on port 8080 with the common tag `application`.
- `SgScheduler.performProcessing()` calls `SgProcessor.process()` directly. An exception reaches `ThreadPoolTaskScheduler`, whose `SchedulerErrorHandler` logs transient network errors as one WARN line and everything else with a stack trace.
- `XpathScraper.parseDocument` wraps every Jsoup `IOException` into `ScraperException`, and `parsePage` wraps that again. The HTTP status survives only as `org.jsoup.HttpStatusException` in the cause chain. XPath and parsing failures are `ScraperException` without an `IOException` cause.
- `SgProcessor` catches and logs calendar export and publish failures; `CalendarPublisher.publish()` also catches its own failures and returns `void`, so the caller cannot tell a publish from a skip or a failure.
- `AbstractTelegramService.sendMessage` / `sendPhotoMessage` catch `TelegramApiException` and log it. A rejected chat arrives as `TelegramApiRequestException` with `getErrorCode() == 403`.
- Spring Boot already exposes JVM, process, `logback_events_total`, MongoDB driver and `tasks_scheduled_execution` meters; this change does not duplicate them.
- Single instance; the injected `Clock` is the only source of current time.

## Goals / Non-Goals

**Goals:**
- One place that owns metric names, labels and pre-registration, so code calls `metrics.something(...)` and tests read meters from a `SimpleMeterRegistry`.
- A new source gets run metrics with one call in its scheduler.
- No behavior change in processing, logging or error handling.

**Non-Goals:**
- Grafana dashboards, alert rules, Prometheus config, or a separate management port.
- Per-event or per-user metrics.
- Tracking users who blocked the bot.
- Histograms or percentiles: count, sum and max are enough for a run every minute.
- Persisting metric state across restarts.

## Decisions

### `BotMetrics` facade in `monitoring/`
A Spring `@Component` wrapping `MeterRegistry`. It holds the meter names as constants and exposes intent methods: `runFinished(source, result, duration)`, `eventsFound(source, n)`, `notification(source, type)`, `telegramSend(kind, result)`, `calendar(source, operation, result)`. Sources are registered with `registerSource(source)`, which pre-creates every fixed label combination with value 0.

- Alternative: inject `MeterRegistry` everywhere and build meters inline. Rejected: names and label values would drift between call sites, and pre-registration would be scattered.
- Alternative: the Micrometer `Observation` API. Rejected: it adds conventions and handlers for no gain at this size.

### Meters

| Meter (Micrometer name → Prometheus) | Type | Labels |
|---|---|---|
| `sched_alert.source.run` → `sched_alert_source_run_seconds_{count,sum,max}` | Timer | `source`, `result` = `ok\|blocked\|network\|broken_page\|internal` |
| `sched_alert.source.last_success` → `sched_alert_source_last_success_seconds` | Gauge | `source` |
| `sched_alert.source.events` → `sched_alert_source_events` | Gauge | `source` |
| `sched_alert.notifications` → `sched_alert_notifications_total` | Counter | `source`, `type` = `NotificationType` except `NONE`, lower case |
| `sched_alert.telegram.sends` → `sched_alert_telegram_sends_total` | Counter | `kind` = `text\|photo`, `result` = `ok\|error` |
| `sched_alert.calendar.operations` → `sched_alert_calendar_operations_total` | Counter | `source`, `operation` = `export\|publish`, `result` = `ok\|error` |
| `sched_alert.telegram.users` → `sched_alert_telegram_users` | Gauge | — |

- One Timer instead of a separate run counter: its `_count` is the run counter, so alerts use `sched_alert_source_run_seconds_count{result="blocked"}`.
- Duration is measured with the injected `Clock` (`Duration.between(start, clock.instant())`) and recorded with `timer.record(duration)`, so tests with `MutableClock` are deterministic.
- Gauges are backed by `AtomicLong` fields held in a per-source map inside `BotMetrics`; Micrometer keeps only a weak reference to the gauge object.
- `last_success` is registered on the first successful run, not at startup, so "never succeeded" is visible as an absent series instead of 1970. `events` follows the same rule.
- `telegram.users` is a gauge function over `TelegramUserRepository::count`, evaluated on scrape. When MongoDB is down the scrape reports NaN for it; that is acceptable and itself a signal.
- Notification types come from `NotificationType` today, which is stopgame-specific. If another source gets its own type enum, the label values are the union; that does not change the meter.

### `env` label from the application
`management.metrics.tags.env: ${APP_ENV:local}` adds `env` to every meter, next to `application`. Test and prod run at the same time and are scraped by one shared Prometheus; Grafana keeps one data source and a dashboard variable `$env`, so each panel is written once as `{env="$env"}`. Alert rules filter on `env="prod"`.

- Alternative: two data sources. Rejected: they need two Prometheus servers, and a dashboard would still switch between them with a variable.
- Alternative: set `env` as a target label in the scrape config. Rejected: the label then depends on who scrapes, and the README alert examples could not rely on it. `up` is the exception: it comes from Prometheus and has only scrape labels, so its alert selects the prod target by `job` or `instance`.

### `FailureType` classification
`enum FailureType { BLOCKED, NETWORK, BROKEN_PAGE, INTERNAL; static FailureType of(Throwable e) }`, label value is `name().toLowerCase()`. It walks the cause chain:
1. `HttpStatusException` with status 403, 429 or 503 → BLOCKED; any other status → NETWORK.
2. Any other `IOException` → NETWORK.
3. Otherwise, if any exception in the chain is `ScraperException` → BROKEN_PAGE.
4. Otherwise → INTERNAL.

Taken from `admin-alerts` unchanged. It is separate from `SchedulerErrorHandler.isTransient`, which answers a different question (log level).

### `SourceRunner` wraps the run and rethrows
`SourceRunner.run(String source, Runnable task)`: notes the start time, runs the task, records `ok` and updates `last_success`; on exception it records `FailureType.of(e)` and **rethrows**. `SgScheduler` calls `runner.run(SgCalendarConfig.SITE_KEY, processor::process)` (`"stopgame"`).

- Rethrowing keeps `SchedulerErrorHandler` logging as it is, and keeps Spring's `tasks_scheduled_execution` outcome truthful.
- Alternative: `ThreadPoolTaskScheduler.setErrorHandler`. Rejected: it sees only failures, and `last_success` needs the success signal and the source name.
- Recording a metric is wrapped so that a metric error is logged and never replaces the task's own exception or result.

### Source registration at startup
`SgScheduler` (or `SgCalendarConfig`) calls `metrics.registerSource("stopgame")` once at construction. This creates zero-valued run timers for every result, notification counters for every type, and calendar counters for both operations and results. Telegram send counters are created in `BotMetrics` itself, since they are not per source.

### Where events and notifications are reported
In `SgProcessor.process()`: after `getData()` succeeds, `metrics.eventsFound(SITE_KEY, webEvents.size())`; in `handle(...)`, when `notification != NONE`, `metrics.notification(SITE_KEY, type)` once per event before the per-user send loop. `eventsFound` is set as soon as the page is parsed, before the run is known to succeed; if a later step (for example saving) fails, the gauge still shows the count of the last parsed page. This matches its meaning ("events on the page"), and the run result shows the failure.

### Telegram results
In `AbstractTelegramService`, after `execute(msg)` → `ok`; in the `catch`: `TelegramApiRequestException` with error code 403 → nothing (the user blocked the bot; that is their choice, not a failure, and would only make alerts noisy), anything else → `error`. The `ok` count is the number of users who received a message; together with `telegram.users` it answers "how many subscribers got the notification". The early return when the bot is disabled records nothing. A text fallback from `sendPhotoMessage` without an image counts as `text`, because that is what is sent.

`AbstractTelegramService` gets `BotMetrics` through its constructor from `TelegramService`.

### Calendar results
- Export: in `SgProcessor.exportCalendar`, `ok` after `calendarExporter.export(...)` returns, `error` in the existing `catch`. The early returns (disabled, nothing saved and file exists) record nothing.
- Publish: `CalendarPublisher.publish()` returns `enum PublishOutcome { SKIPPED, PUBLISHED, FAILED }` instead of `void`. `SKIPPED` covers disabled, missing file, unchanged, postponed and "already published". `SgProcessor.publishCalendar` maps `PUBLISHED → ok`, `FAILED → error`, nothing for `SKIPPED`. A local read failure (`IOException` on the file) is `FAILED`.
- Alternative: give `CalendarPublisher` a `BotMetrics` and a source name. Rejected: the class is a reusable, Spring-free component with its own unit tests; a return value keeps it that way and is easier to assert.

### Infra removal
`prometheus` and `grafana` services, the `sched-alert-bot-grafana-data` volume, the `depends_on: prometheus` entries and `prometheus.yml` are removed. Port 8080 stays published, so the shared monitoring container can scrape it.

### Removing `admin-alerts`
The `openspec/changes/admin-alerts/` directory is deleted in the same change. Its admin flag, Telegram alert texts, throttling state and `alerts.reminder-interval` are dropped; external alert rules replace them.

## Risks / Trade-offs

- [`/actuator/prometheus` on the public port reveals operational data, not secrets] → Accepted, as today. A separate management port or network restriction is a deployment decision for the shared monitoring setup.
- [Restart resets counters and removes `last_success` until the next success] → Prometheus `increase()` handles counter resets; alert rules should treat an absent `last_success` together with `process_start_time_seconds`, documented in the README.
- [A Cloudflare challenge page answers 200 and is classified `broken_page`, not `blocked`] → The log line still has the error message.
- [A one-off timeout becomes one `network` count] → Alert rules use thresholds over a window; the README examples do.
- [The `CalendarPublisher.publish()` signature changes] → Only `SgProcessor` and `CalendarPublisherTest` call it.

## Migration Plan

Deploy as usual. No database migration. Set `APP_ENV` in each deployment's `.env` (`prod`, `test`); without it metrics are labeled `env="local"`. The external Prometheus must scrape `http://<host>:8080/actuator/prometheus`. Rollback is a redeploy of the previous image; external alert rules on the new meters then see absent series.
