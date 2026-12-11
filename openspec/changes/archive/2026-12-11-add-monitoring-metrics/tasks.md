# Tasks

## 1. Metrics core

- [x] 1.1 Add `monitoring/FailureType` with `of(Throwable)` and a lower-case label value, as in design.md; verify with unit tests: HTTP 403/429/503 → BLOCKED, HTTP 404 and `SocketTimeoutException` → NETWORK (both wrapped twice in `ScraperException` the way `XpathScraper` does), plain `ScraperException` → BROKEN_PAGE, `RuntimeException` → INTERNAL
- [x] 1.2 Add `monitoring/BotMetrics` with the meters, label values and `registerSource(source)` from design.md, including the `telegram.users` gauge over `TelegramUserRepository::count`; verify with unit tests on a `SimpleMeterRegistry`: after `registerSource("stopgame")` every run result, notification type (except `NONE`) and calendar operation/result exists with 0, Telegram send combinations (`text|photo` × `ok|error`) exist with 0, and `last_success` / `events` are absent
- [x] 1.3 Add `monitoring/SourceRunner.run(source, task)`: duration from the injected `Clock`, `ok` + `last_success` on success, classified result + rethrow on failure, metric errors logged and never masking the task outcome; verify with unit tests using `MutableClock` and `SimpleMeterRegistry`: success records `ok` with the clock-measured duration and sets `last_success`; a 503 failure records `blocked`, rethrows the same exception and leaves `last_success` unchanged; a failing meter registry does not change the task result

## 2. Instrument the stopgame run

- [x] 2.1 Make `SgScheduler` register the source and call `runner.run(SgCalendarConfig.SITE_KEY, processor::process)`; verify with an integration test in `SgIntegrationTest`: serving `a-b-c.html` increases `sched_alert_source_run_seconds_count{result="ok"}` and sets `last_success` to the `MutableClock` time; `XpathScraper.parseDocument` spied to throw `HttpStatusException` 429 increases `result="blocked"`, saves nothing and sends nothing
- [x] 2.2 Report events found and notifications in `SgProcessor` as in design.md; verify with integration tests on the existing HTML fixtures: three events on the page → `events` = 3; `no-events.html` → 0; a run with a new event, a canceled event, a renamed event and an event returned after cancel increases `new`, `canceled`, `update`, `returned` by one each regardless of the number of registered users; LIVE → disappeared increases only `live`; an unchanged run changes no notification counter; saved events and sent messages are the same as before (existing assertions still pass)

## 3. Telegram and calendar

- [x] 3.1 Record Telegram send results in `AbstractTelegramService` (`ok` / `error`; nothing for `TelegramApiRequestException` 403 and nothing when the bot is disabled; image-less photo counts as `text`); verify with tests in `TelegramServiceTest` with a stubbed `execute`: a successful photo, a 403 text leaves every counter unchanged, a network error counts `error`, the disabled bot counts nothing; and in `SgIntegrationTest` a notification to two registered users increases `ok` by two
- [x] 3.2 Change `CalendarPublisher.publish()` to return `PublishOutcome { SKIPPED, PUBLISHED, FAILED }`; verify by updating `CalendarPublisherTest` so each existing case asserts its outcome (disabled, missing file, unchanged, postponed, already published → SKIPPED; put and conflict retry → PUBLISHED; GitHub or file read error → FAILED)
- [x] 3.3 Record calendar export and publish results in `SgProcessor.exportCalendar` / `publishCalendar`; verify with integration tests: a run that saves a change → `export`/`ok`; a run that saves nothing with the file present → no export count; a publisher returning FAILED → `publish`/`error`; SKIPPED → no publish count

## 4. Docs, infra and OpenSpec housekeeping

- [x] 4.1 Add a "Monitoring" section to README: endpoint, table of the meters and labels, the absent-until-first-success rule, built-in meters worth alerting on (`up`, `logback_events_total{level="error"}`, `process_start_time_seconds`), and example alert expressions (no success for 30 min, blocked/broken_page over a window, Telegram `error`, delivered messages vs. registered users, calendar `publish` `error`, errors in logs); replace the TODO "Send critical exceptions to admins" with a checked item about metrics for external alerts; verify every meter name in the README matches `BotMetrics`
- [x] 4.2 Remove the `prometheus` and `grafana` services, the Grafana volume and the `depends_on: prometheus` entries from `docker-compose.yml`, and delete `prometheus.yml`; verify `docker compose config` succeeds
- [x] 4.3 Delete `openspec/changes/admin-alerts/`, and in `guard-against-broken-scraping/proposal.md` answer the open question "How should failures be surfaced?" with a reference to `add-monitoring-metrics`; verify `openspec list` no longer shows `admin-alerts` and `openspec validate guard-against-broken-scraping` passes

## 5. Review follow-up

- [x] 5.1 Add the `env` metric tag from `APP_ENV` (default `local`) in `application.yml`, document it and filter the README alert examples by `env="prod"`; move the calendar publish outcome mapping into `BotMetrics.calendarPublish`; verify with `SgIntegrationTest` (a run meter has `env="local"`) and `BotMetricsTest` (PUBLISHED → `ok`, FAILED → `error`, SKIPPED → nothing)

## 6. Final checks

- [x] 6.1 Start the app locally and check `curl localhost:8080/actuator/prometheus | grep sched_alert_` lists the zero-valued meters right after startup and the run meters after the first scheduled run
- [x] 6.2 Run `openspec validate add-monitoring-metrics --strict` and `./gradlew test`; verify both pass

## Workflow follow-up

- Archive the change in the same branch before merge (`/opsx:archive`), syncing `service-metrics` into `openspec/specs/`.
- No Mermaid diagram update: event status transitions and notifications do not change.
