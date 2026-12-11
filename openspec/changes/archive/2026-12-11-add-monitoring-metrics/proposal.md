# Proposal

## Why

When a scheduled run fails, the exception only reaches the logs. Nobody notices that the bot has stopped working until subscribers notice missing notifications. This happens when stopgame.ru blocks the bot (HTTP 403/429/503), when the page cannot be fetched, when the markup breaks (`ScraperException`), when Telegram rejects messages, or when the calendar cannot be published. Alerting will live in an external Grafana shared with other projects; the bot only has to expose the data it needs. This replaces the `admin-alerts` change: the bot does not message admins itself, and the README TODO "Send critical exceptions to admins" is covered by external alerts on these metrics.

## What Changes

- Every scheduled source run is measured: its result and duration. Failures are classified as: site blocks the bot (HTTP 403, 429, 503), network or other HTTP error, broken page (scraping error), or internal error (anything else, for example MongoDB). Run behavior and error logging stay as they are.
- New metrics on the existing `/actuator/prometheus` endpoint:
  - source runs by source and result, with duration;
  - time of the last successful run per source;
  - number of events found on the source page in the last successful run;
  - notifications decided per source and notification type;
  - Telegram messages delivered and failed, by message kind; a recipient who blocked the bot is not reported;
  - calendar export and publish attempts by source and result;
  - number of registered (subscribed) Telegram users.
- Every result and type value of these metrics is visible as zero from startup, so an external alert sees the first failure.
- Every metric carries an `env` label from `APP_ENV`, so a test and a prod instance running at the same time do not mix in a shared Prometheus.
- The README documents the metrics and example alert expressions for Grafana.
- The `admin-alerts` change is removed; its failure classification and run metrics move here. No admin flag, no admin messages.
- `docker-compose.yml` no longer starts Prometheus and Grafana, and `prometheus.yml` is removed: collection and alerting run in a separate shared container.
- Affected users: none. No Telegram user receives new or different messages. No event status (NEW, SCHEDULED, LIVE, FINISHED, CANCELED) or status transition changes, and no notification is added or removed.

## Capabilities

### New Capabilities
- `service-metrics`: which operational and business metrics the bot exposes for external monitoring, how source run failures are classified, and how each metric reacts to runs, notifications, Telegram sends and calendar operations.

### Modified Capabilities
<!-- none: event-lifecycle, event-notifications, calendar-export and calendar-publishing requirements do not change; only measurement is added -->

## Impact

- Code: new package `monitoring/` (`BotMetrics`, `FailureType`, `SourceRunner`); `SgScheduler` runs through `SourceRunner`; `SgProcessor` reports events found, notifications and calendar results; `AbstractTelegramService` reports send results; `CalendarPublisher.publish()` returns its outcome instead of `void`.
- API: new meters on `/actuator/prometheus`; existing endpoint exposure unchanged.
- Config: new environment variable `APP_ENV` (default `local`), exposed as the `env` label of every metric, so that test and prod instances scraped by one Prometheus stay apart.
- Deployment: Prometheus and Grafana services and `prometheus.yml` removed from this repository. The external Prometheus scrapes `/actuator/prometheus` on port 8080.
- Database: no schema change, no migration.
- OpenSpec: `openspec/changes/admin-alerts/` deleted; `guard-against-broken-scraping` open question about surfacing failures answered with a reference to this change.
- Out of scope: Grafana dashboards and alert rules, Prometheus configuration, in-bot admin notifications, retry or backoff after a block, a separate management port.
