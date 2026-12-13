# Proposal

## Why

When stopgame.ru changes its markup, the scraper does not fail. It returns wrong data, and the processor treats that data as real. If the event selector stops matching, `parse()` returns an empty list. In one run every SCHEDULED event is then reported to all subscribed Telegram users as "❌ Отмена события", and every LIVE event silently becomes FINISHED. If an inner selector such as `name` breaks, `getString` returns `""`, and every event is announced as "🆙 Обновление события" with an emptied field. An empty list cannot simply be treated as a failure, because the site legitimately shows an empty schedule when no streams are planned.

## What Changes

- The scraper distinguishes an empty schedule from broken markup. A page with zero events is accepted only if the site's explicit empty-schedule placeholder is present. In the current page this is `<div class="empty">Нет запланированных стримов</div>` inside `_streams-list_`, as seen in `test/resources/web/stopgame/events/no-events.html`.
- The placeholder is matched by a new selector in `application.yml`, `site.stopgame.scraper.selector.empty`, not in code. Every future source needs the same selector.
- If a page has zero events and no placeholder, the scraper throws `ScraperException`. The processing run is aborted: nothing is saved and no Telegram message is sent.
- Required fields: an event without `id` or `name` fails the whole page with `ScraperException`, instead of producing an entry with empty values. This resolves the existing `//TODO check required fields` in `SgScraper`. The list of required fields is fixed in code, not configured.
- A date or time that cannot be parsed also fails the page with `ScraperException`. Today it fails with a bare `DateTimeParseException`, which the run metric counts as `internal` instead of `broken_page`.
- Affected statuses: SCHEDULED and LIVE events are no longer moved to CANCELED / FINISHED, and no changed fields are reported, because of a scraping failure. All subscribed Telegram users stop receiving these false notifications. Behavior on a correctly parsed page does not change.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `event-lifecycle`: adds requirements on when a scraped page counts as valid (empty schedule vs. broken markup, required event fields, unparseable date) and that a run on a broken page changes no stored event and sends no notification.

## Impact

- `web/XpathScraper`: a shared way to select a list of items that fails when the list is empty and no empty-schedule placeholder is found, so future sources reuse it.
- `site/stopgame/SgScraper`: uses it, checks required fields, wraps date parsing errors.
- `application.yml`: new property `site.stopgame.scraper.selector.empty`. It has a default in `application.yml`, so existing deployments need no config change.
- Tests: `SgScraperTest`, `SgIntegrationTest`, new HTML fixtures in `src/test/resources/web/stopgame/events/`.
- Monitoring: a broken page is counted as `result="broken_page"` in `sched_alert_source_run_seconds_count` (from `add-monitoring-metrics`); the external alert on it becomes the way an outage is noticed.
- No MongoDB schema change, no Mongock migration, no Telegram template change.

## Decisions on earlier open questions

- Required fields are `id` and `name`. `participants`, `description` and `imageUrl` can legitimately be empty and are not checked. `date` is checked by parsing it.
- A partially broken page fails as a whole. Skipping only the invalid events is dangerous: a skipped SCHEDULED event looks like it disappeared and would be reported as canceled.
- A sharp drop in the number of events on a non-empty page is not guarded. It could be a real schedule change, and any threshold would be a guess.
- Failures are surfaced through the `broken_page` run metric and its external alert.
- Repeated failures are not throttled: each failed run logs one error, as today. The alert, not the log, is the escalation path.

## Assumptions

- The placeholder markup is stable enough to serve as a structural marker. The selector matches the `_streams-list_` class prefix without the build hash and does not match the placeholder text. The fixture is from April 2025, so the placeholder should be checked against the live site when the schedule is empty. If the placeholder breaks while the schedule is really empty, the only cost is skipped runs with nothing to process. That failure mode is safe.
- The placeholder is checked only when zero events are found, so a change to its markup has no effect while events are present.
- An aborted run is retried by the next cron tick (`0 * * * * *`, every minute); no additional retry logic is needed.
- A fetch failure already throws `ScraperException` (`XpathScraper.parsePage`); this change handles pages that load but parse to wrong data.
- This is not a regression introduced by `fix-event-lifecycle-notifications`, since production behaves the same today. The new CANCELED / FINISHED rules make a broken page more visible.
