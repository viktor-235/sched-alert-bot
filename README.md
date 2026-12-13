# sched-alert-bot

## Description
The `sched-alert-bot` project is designed to parse event schedules from various websites and send notifications via Telegram.  
It was originally developed to parse the streaming schedule from stopgame.ru, but it's implemented in a flexible way to support additional sources.

## Technologies
- Java
- Spring Boot
- MongoDB
- [jsoup](https://jsoup.org/) for parsing web pages
- [JaVers](https://javers.org/) for detecting changes
- [FreeMarker](https://freemarker.apache.org/) for generating messages from templates
- [TelegramBots](https://github.com/rubenlagus/TelegramBots) for notifying users
- [iCal4j](https://github.com/ical4j/ical4j) for the calendar export

## Configuration
Application settings are located in the `resources/application.properties` file and the `.env` file.  
Make sure you have configured the MongoDB connection and Telegram API credentials (`BOT_TOKEN`, `BOT_NAME`). Copy [`.env.example`](.env.example) to `.env` for the list of variables.  
Telegram is optional: without `BOT_TOKEN` the bot is disabled and no messages are sent, while events are still scraped, saved and exported to the calendar. `docker compose` works without `.env` in that case.

### Calendar export
Each site can write its schedule to an iCalendar (`.ics`) file that calendar apps can import or subscribe to. The export is off unless `enabled` is set; the bundled `application.yml` enables it for stopgame. Settings for stopgame are under `site.stopgame.ics` in `application.yml`:

| Setting | Default | Description |
|---|---|---|
| `enabled` | `false` | Write the calendar file |
| `path` | `./ics/stopgame/streams.ics` | File location; missing directories are created |
| `default-event-duration` | `120m` | Event duration when the real one is unknown |
| `past-period` | `3y` | How far back events are kept in the file |
| `url` | `https://www.twitch.tv/stopgameru` | Stream link added to every event |
| `time-zone` | `Europe/Moscow` | Zone of event times in the file, e.g. the zone the site announces times in. Calendar apps still show events in their own zone; Apple Calendar also shows this zone's time. When not set, times are written in UTC |
| `name` | `StopGame — Стримы` | Calendar name shown by calendar apps on subscribe (`NAME` and `X-WR-CALNAME`). When not set, apps show the URL or the file name |

`path`, `url` and `default-event-duration` are required when the export is enabled; the application does not start without them. Any setting can be overridden with an environment variable, e.g. `SITE_STOPGAME_ICS_ENABLED=true`.

The file holds the stored scheduled, live and finished events and is rewritten after every run that saves a change, or when it is missing. Canceled events are removed from the file: subscribed calendars drop them on refresh, while a calendar that imported the file once keeps them. Scheduled and live events use the scheduled time and the default duration; finished streams use their real start and end. Times are written in `time-zone`, or in UTC when it is not set. The event description (text, participants and links to Twitch, YouTube, the web calendar page and StopGame) comes from the FreeMarker template `src/main/resources/templates/stopgame-calendar.txt.ftl`; the links are in the description because Google Calendar ignores the event `URL`.

In Docker the app writes to `/app/ics`; `docker-compose.yml` mounts it as `./ics`.

### Calendar publishing
The exported file can be published to a separate GitHub repository served by GitHub Pages, so calendar apps can subscribe to it by URL. The bot commits through the GitHub Contents API and changes only its own calendar file. Publishing is off unless `enabled` is set; the bundled `application.yml` enables it for stopgame, so `CALENDAR_GITHUB_TOKEN` must be set, or publishing turned off with `SITE_STOPGAME_ICS_PUBLISH_ENABLED=false`. Settings for stopgame are under `site.stopgame.ics.publish` in `application.yml`:

| Setting | Default | Description |
|---|---|---|
| `enabled` | `false` | Publish the calendar file; requires the calendar export to be enabled |
| `repository` | `viktor-235/sched-alert-calendars` | Target repository, `owner/name` |
| `branch` | `main` | Target branch |
| `path` | `stopgame/streams.ics` | File path in the repository |
| `min-interval` | `10m` | Minimum time between publish attempts |
| `token` | `${CALENDAR_GITHUB_TOKEN}` | GitHub token; set `CALENDAR_GITHUB_TOKEN` in `.env` |
| `api-url` | `https://api.github.com` | GitHub REST API base URL |
| `commit-message` | `Update calendar` | Message of the bot's commits |

`repository`, `path` and `token` are required when publishing is enabled; the application does not start without them.

After each run the file is committed if it differs from the published one and at least `min-interval` has passed since the last attempt; changes made in between go into the next commit. An unchanged file is never committed, also after a restart. A failure (network, expired token, GitHub outage) is logged and retried after `min-interval`; it does not affect saving, the local export or notifications.

One-time setup:
1. Create a public repository for the calendars ([viktor-235/sched-alert-calendars](https://github.com/viktor-235/sched-alert-calendars)) and commit an empty `.nojekyll` file to the root of `main`, so Pages serve files as is. The repository must not be empty: the bot writes to an existing branch.
2. In the repository settings → Pages, deploy from the `main` branch, root folder.
3. Create a [fine-grained personal access token](https://github.com/settings/personal-access-tokens/new) with access to that repository only and the single permission Contents: Read and write. Put it into `.env` as `CALENDAR_GITHUB_TOKEN`. The token expires: note the date and replace it before then; an expired token shows up as `Failed to publish calendar` errors in the log.

The calendar is then available at `https://viktor-235.github.io/sched-alert-calendars/stopgame/streams.ics`. Use `webcal://viktor-235.github.io/sched-alert-calendars/stopgame/streams.ics` for a one-click subscribe link. Each site gets its own folder, with the calendar file named after its content (`<site>/<content>.ics`), so a page for the site can sit next to it as `<site>/index.html` and be served at `/sched-alert-calendars/<site>/`. Keep the URL stable once shared: subscribers keep it in their calendar apps, and Pages cannot redirect them to a new one.

## Monitoring
The application exposes metrics in Prometheus format at `/actuator/prometheus` on port 8080; every metric has the labels `application="sched-alert-bot"` and `env`. Prometheus, Grafana and alert rules are not part of this repository: an external Prometheus scrapes `http://<host>:8080/actuator/prometheus`.

`env` comes from the `APP_ENV` environment variable (default `local`). Set it in each deployment's `.env`, e.g. `APP_ENV=prod` and `APP_ENV=test`, so that instances scraped by one Prometheus stay apart. In Grafana keep one data source and add a dashboard variable `env` (query `label_values(sched_alert_source_run_seconds_count, env)`); write every panel once with `{env="$env"}` and switch between deployments with the drop-down. Alert rules cannot use dashboard variables: filter them by `env="prod"`, as in the examples below.

Metrics of the bot:

| Metric | Type | Labels | Meaning |
|---|---|---|---|
| `sched_alert_source_run_seconds_count`, `_sum`, `_max` | summary | `source`, `result` = `ok`, `blocked`, `network`, `broken_page`, `internal` | Scheduled source runs by result and their duration. `blocked`: the site answered HTTP 403, 429 or 503; `network`: timeout, connection error or another HTTP error; `broken_page`: the page loaded but could not be scraped (no events and no empty-schedule marker, an event without id or name, or a date that cannot be parsed); such a run saves and sends nothing; `internal`: any other error, e.g. MongoDB |
| `sched_alert_source_last_success_seconds` | gauge | `source` | Time of the last successful run, epoch seconds |
| `sched_alert_source_events` | gauge | `source` | Events found on the page by the last scrape |
| `sched_alert_notifications_total` | counter | `source`, `type` = `new`, `update`, `live`, `canceled`, `returned` | Notifications decided, one per event whatever the number of recipients |
| `sched_alert_telegram_sends_total` | counter | `kind` = `text`, `photo`; `result` = `ok`, `error` | Telegram messages sent, including replies to commands. A recipient who blocked the bot (HTTP 403) is not counted |
| `sched_alert_calendar_operations_total` | counter | `source`, `operation` = `export`, `publish`; `result` = `ok`, `error` | Calendar file writes and publish attempts. Skips (nothing changed, interval not passed, disabled) are not counted |
| `sched_alert_telegram_users` | gauge | — | Registered Telegram users; NaN when MongoDB is unavailable |
| `sched_alert_build_info` | info (gauge in the classic text format), always 1 | `version` | Version of the running jar: the release tag it was built from, e.g. `v2.1.0` or `v2.1.0-rc1`, the same as the Docker image tag; `unknown` for a build without build info |

Every label combination of the run, notification, Telegram and calendar metrics is exposed with value 0 from startup, so an alert sees the first increase. `sched_alert_source_last_success_seconds` and `sched_alert_source_events` are absent until the first successful run (scrape) after startup: an absent series means "no success since the start", not an error of the exporter. Counters start from zero after a restart; `increase()` and `rate()` handle that.

Built-in metrics worth alerting on: `up` (the scrape itself), `logback_events_total{level="error"}` (errors in the log), `process_start_time_seconds` (restarts).

Example alert expressions:

```promql
# No successful stopgame run for 30 minutes
time() - sched_alert_source_last_success_seconds{env="prod",source="stopgame"} > 1800

# No successful run since a start more than 30 minutes ago
absent(sched_alert_source_last_success_seconds{env="prod",source="stopgame"})
  and on() (time() - process_start_time_seconds{application="sched-alert-bot",env="prod"} > 1800)

# The site blocks the bot or the markup changed
increase(sched_alert_source_run_seconds_count{env="prod",result=~"blocked|broken_page"}[30m]) >= 3

# Telegram rejects messages
increase(sched_alert_telegram_sends_total{env="prod",result="error"}[1h]) > 0

# Fewer than half of the expected messages were delivered (users who blocked the bot also lower it)
sum(increase(sched_alert_telegram_sends_total{env="prod",result="ok"}[1h]))
  < 0.5 * sum(increase(sched_alert_notifications_total{env="prod"}[1h])) * scalar(sched_alert_telegram_users{env="prod"})

# The calendar cannot be published, e.g. the GitHub token expired
increase(sched_alert_calendar_operations_total{env="prod",operation="publish",result="error"}[1h]) > 0

# Errors in the log
increase(logback_events_total{application="sched-alert-bot",env="prod",level="error"}[15m]) > 0

# The bot is down or not scraped. `up` comes from Prometheus, not from the bot, so it has no `env`:
# select the prod target by its scrape labels (job or instance)
up{job="sched-alert-bot",instance="<prod-host>:8080"} == 0
```

Deploy annotations and the running version in Grafana:

```promql
# Annotation query (Prometheus data source, step 1m, title `{{version}}`): true only in the first
# minutes after a new version appears. A restart of the same version is not marked, unless the bot
# was down longer than the Prometheus staleness window (5 minutes)
sched_alert_build_info{env="prod"} unless sched_alert_build_info{env="prod"} offset 2m

# Running version, e.g. a Stat or Table panel showing the `version` label
sched_alert_build_info{env="$env"}

# Add the version label to any bot metric
sched_alert_source_events{env="$env"} * on(application, env) group_left(version) sched_alert_build_info
```

## Development
The entry point is a scheduler class, e.g., `SgScheduler`.

Workflow from task to release, commit and PR conventions: [CONTRIBUTING.md](CONTRIBUTING.md).

## TODO
- [x] Add automatic Docker image build
- [x] Set up MongoDB audit
- [x] Format date (currently just in MSK timezone)
- [ ] Request user timezone via the bot and use it when displaying dates. This requires generating messages individually for each user
- [x] Escape values when formatting messages
- [x] Expose metrics for external alerts on failed runs, Telegram and calendar errors (replaces sending critical exceptions to admins)
- [ ] Retry page fetch on transient network errors (e.g. connect timeout), so a single failure does not count as a failed run
- [ ] Move configuration to the database, with default values in properties
- [x] Rewrite using XPath if it allows attribute extraction
- [x] Subscribe to calendar via link
- [x] Add Twitch/YouTube links during live streams
- [ ] Prevent sending past events
- [x] Add stream cover image
- [x] Telegram command `/status`
- [ ] Telegram command to trigger check manually (without waiting for cron)
- [ ] Decide how to handle status flapping around stream start. The site hides an event for a few minutes at its start time, so it goes SCHEDULED → FINISHED → LIVE (7 times in prod logs 2026-10-18…25). The site can also wrongly mark another stream live, then revert: on 2026-10-24 this caused a false "🔴 В эфире" for event 2470 and a second one for 2501. Ideas: a grace period before FINISHED near the start time; no repeated LIVE if `startedAt` is recent
- [x] Notify about canceled streams  
