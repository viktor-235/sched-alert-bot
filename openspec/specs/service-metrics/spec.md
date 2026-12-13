# service-metrics Specification

## Purpose

Exposes operational and business metrics of the bot in Prometheus format, so that an external monitoring system can detect and alert when scraping, notifications or calendar publishing stop working.

## Requirements

### Requirement: Metrics endpoint
The application SHALL expose all metrics of this capability in Prometheus text format at `/actuator/prometheus` on the application port, with the `application` tag and an `env` tag taken from the `APP_ENV` environment variable (`local` when not set). Metric labels SHALL NOT contain event ids, event names, user ids, chat ids or other unbounded values.

#### Scenario: Scrape
- **WHEN** an external Prometheus requests `/actuator/prometheus`
- **THEN** the response contains the metrics of this capability with the `application="sched-alert-bot"` label

#### Scenario: Test and prod side by side
- **WHEN** one instance runs with `APP_ENV=prod` and another with `APP_ENV=test`, and both are scraped by one Prometheus
- **THEN** the metrics of the first have `env="prod"`, those of the second `env="test"`

#### Scenario: Environment not set
- **WHEN** the application runs without `APP_ENV`
- **THEN** its metrics have `env="local"`

#### Scenario: No per-event labels
- **WHEN** a run processes several events and sends notifications
- **THEN** no metric of this capability has a label with an event id, event name or chat id

### Requirement: Failure classification
Every failed source run SHALL be classified as exactly one of: `blocked` (the site answered HTTP 403, 429 or 503), `network` (timeout, connection error or any other HTTP error), `broken_page` (the page loaded but could not be scraped), or `internal` (any other error during the run).

#### Scenario: Rate limited
- **WHEN** the site answers HTTP 429
- **THEN** the run is classified as `blocked`

#### Scenario: Not found
- **WHEN** the site answers HTTP 404
- **THEN** the run is classified as `network`

#### Scenario: Connection timeout
- **WHEN** fetching the page times out
- **THEN** the run is classified as `network`

#### Scenario: Broken markup
- **WHEN** the page loads but scraping fails
- **THEN** the run is classified as `broken_page`

#### Scenario: Database unavailable
- **WHEN** the page is scraped but saving events fails
- **THEN** the run is classified as `internal`

### Requirement: Source run metric
Every scheduled source run SHALL be counted and timed under labels `source` and `result`, where `result` is `ok` or the failure class. Measuring a run SHALL NOT change its outcome: a failed run SHALL still be logged as before and the next scheduled run SHALL still execute.

#### Scenario: Successful run
- **WHEN** a stopgame run succeeds
- **THEN** the run count for `source="stopgame"`, `result="ok"` increases by one and its duration is recorded

#### Scenario: Blocked run
- **WHEN** a stopgame run fails with HTTP 503
- **THEN** the run count for `source="stopgame"`, `result="blocked"` increases by one, the error is logged, and the next scheduled run executes

### Requirement: Last successful run metric
The application SHALL expose per source the time of the last successful run in epoch seconds. A failed run SHALL NOT change it. Before the first successful run after startup, the metric SHALL be absent for that source.

#### Scenario: Success after failures
- **WHEN** a stopgame run succeeds after several failed runs
- **THEN** the last-success time for `source="stopgame"` equals the time of that run

#### Scenario: Failure
- **WHEN** a stopgame run fails
- **THEN** the last-success time for `source="stopgame"` keeps its previous value

#### Scenario: Never succeeded since startup
- **WHEN** the application started and every stopgame run has failed
- **THEN** there is no last-success time for `source="stopgame"`

### Requirement: Events found metric
After every run in which the source page was scraped, the application SHALL expose per source the number of events found on the page. A run that fails before the page is scraped SHALL NOT change it. Before the first scraped page after startup, the metric SHALL be absent for that source.

#### Scenario: Page with events
- **WHEN** a stopgame run finds three events on the page
- **THEN** the events-found value for `source="stopgame"` is 3

#### Scenario: Empty schedule
- **WHEN** a stopgame run succeeds on a page without events
- **THEN** the events-found value for `source="stopgame"` is 0

#### Scenario: Site blocks the bot
- **WHEN** a stopgame run fails with HTTP 429 after an earlier run found three events
- **THEN** the events-found value for `source="stopgame"` stays 3

### Requirement: Notification metric
Every event notification decided during a run SHALL be counted once per event, under labels `source` and `type`, where `type` is the notification type in lower case: `new`, `update`, `live`, `canceled` or `returned`. Events without a notification SHALL NOT be counted. The count SHALL NOT depend on the number of recipients.

#### Scenario: New and canceled events
- **WHEN** a run finds one new event and one SCHEDULED event disappears before its start, and two users are registered
- **THEN** the counts for `type="new"` and `type="canceled"` each increase by one

#### Scenario: Changed event
- **WHEN** a SCHEDULED event changes its name
- **THEN** the count for `type="update"` increases by one

#### Scenario: Live and finished
- **WHEN** a SCHEDULED event becomes LIVE in one run and disappears from the site in a later run
- **THEN** the count for `type="live"` increases by one, and the FINISHED transition, which sends no notification, changes no count

#### Scenario: Returned after cancel
- **WHEN** a CANCELED event appears on the site again
- **THEN** the count for `type="returned"` increases by one

#### Scenario: Unchanged event
- **WHEN** an event on the site has no status change and no notified field change
- **THEN** no notification count changes

### Requirement: Telegram send metric
Every Telegram message sent to a user SHALL be counted under labels `kind` (`text` or `photo`) and `result`: `ok` when delivered, `error` for any failure except one. When Telegram answers that the bot may not write to the chat (HTTP 403, the user blocked the bot), the send SHALL NOT be counted. Nothing is counted when the bot is disabled.

#### Scenario: Delivered to every subscriber
- **WHEN** a notification with an image is sent to three registered users successfully
- **THEN** the count for `kind="photo"`, `result="ok"` increases by three

#### Scenario: User blocked the bot
- **WHEN** Telegram rejects a message with HTTP 403
- **THEN** no Telegram send count changes

#### Scenario: Telegram unavailable
- **WHEN** a send fails with a network error
- **THEN** the count for the message kind with `result="error"` increases by one and processing continues

#### Scenario: Bot disabled
- **WHEN** no bot token is configured and a notification is due
- **THEN** no Telegram send count changes

### Requirement: Calendar metric
Every calendar export that writes the file and every publish attempt that calls GitHub SHALL be counted under labels `source`, `operation` (`export` or `publish`) and `result` (`ok` or `error`). A run that skips the export or publish because nothing changed, the interval has not passed, or the feature is disabled SHALL NOT be counted.

#### Scenario: Publish failure
- **WHEN** publishing the stopgame calendar fails because the token expired
- **THEN** the count for `source="stopgame"`, `operation="publish"`, `result="error"` increases by one

#### Scenario: Nothing to publish
- **WHEN** the local calendar equals the published one
- **THEN** no calendar count changes

#### Scenario: Export written
- **WHEN** a run saves a change and the stopgame calendar file is rewritten
- **THEN** the count for `source="stopgame"`, `operation="export"`, `result="ok"` increases by one

### Requirement: Registered users metric
The application SHALL expose the current number of registered Telegram users.

#### Scenario: New user
- **WHEN** a new user sends `/start`
- **THEN** the registered-users value increases by one

### Requirement: Build info metric
The application SHALL expose, from startup, exactly one build info series with value 1 and a `version` label holding the version the application was built as, equal to the release tag it was built from (the same tag as the Docker image). When the version is not known, `version` SHALL be `unknown` and the application SHALL still start. The version SHALL NOT change while the application runs.

#### Scenario: Release build
- **WHEN** the application built from tag `v2.1.0` runs with `APP_ENV=prod`
- **THEN** `/actuator/prometheus` contains the build info series with `version="v2.1.0"`, `env="prod"`, `application="sched-alert-bot"` and value 1

#### Scenario: Release candidate
- **WHEN** the application built from tag `v2.1.0-rc1` runs with `APP_ENV=test`
- **THEN** the build info series has `version="v2.1.0-rc1"` and `env="test"`

#### Scenario: Deploy of a new version
- **WHEN** an instance running `v2.0.0` is replaced by one built from `v2.1.0`
- **THEN** the build info series with `version="v2.1.0"` appears and the one with `version="v2.0.0"` is no longer exposed

#### Scenario: Version not known
- **WHEN** the application runs from a build without version information
- **THEN** it starts normally and the build info series has `version="unknown"`

### Requirement: Known values visible from startup
Every combination of the fixed label values of the run, notification, Telegram send and calendar counters SHALL be exposed with value 0 from startup, for every configured source, so that an increase from zero is visible to an external alert.

#### Scenario: Fresh start
- **WHEN** the application has just started and no run has finished yet
- **THEN** the run count for `source="stopgame"`, `result="blocked"` is exposed with value 0

### Requirement: No change to processing
Collecting metrics SHALL NOT change which events are saved, which statuses they get, which notifications are sent, or what is exported and published. A failure to record a metric SHALL NOT fail a run.

#### Scenario: Normal run
- **WHEN** a run processes a page with new, changed and disappeared events
- **THEN** saved events and sent notifications are the same as without metrics
