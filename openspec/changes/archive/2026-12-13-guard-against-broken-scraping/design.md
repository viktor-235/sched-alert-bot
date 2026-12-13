# Design

## Context

- `SgScraper.parse()` calls `XpathScraper.parsePage(url, eventSelector)`, which fetches the page and returns the matched elements. Zero matches yield an empty list, and nothing distinguishes that from an empty schedule.
- `XpathScraper.getString` returns `""` when a selector matches nothing, so a broken inner selector produces events with empty fields.
- `SgScraper.extractDate` throws a bare `DateTimeParseException`. `FailureType.of` classifies a run by its cause chain and only maps `ScraperException` to `BROKEN_PAGE`, so today an unparseable date is counted as `internal`.
- `SgProcessor.process()` calls `getData()` → `pageParser.parse()` first, before any save, notification, calendar export or publish. An exception from `parse()` therefore aborts the run before any side effect. `SourceRunner` logs it, records the run metric and rethrows; the scheduler fires again on the next cron tick.
- The only empty-schedule fixture is `no-events.html` (April 2025): `<div class="_streams-list_11xp0_102"><div id="w0" class="list-view"><div class="empty">Нет запланированных стримов</div></div></div>`.

## Goals / Non-Goals

**Goals:**
- A page that loads but parses to wrong data fails the run with `ScraperException`, counted as `broken_page`.
- An empty schedule with the placeholder keeps working as today.
- The empty-or-broken check is reusable by future sources; only the selectors are source-specific.

**Non-Goals:**
- Guarding against a sharp drop in the number of events on a non-empty page.
- Throttling or de-duplicating the error log during a long outage.
- Validating optional fields (`participants`, `description`, `imageUrl`).
- Any change to processing on a valid page, to statuses, templates or storage.

## Decisions

### Shared list selection in `XpathScraper`

Add `Elements parseList(String url, String itemXpath, String emptyXpath)` to `XpathScraper`:

1. fetch the document once (`parseDocument`);
2. select `itemXpath`; if non-empty, return the items;
3. otherwise select `emptyXpath`; if it matches, return the empty list;
4. otherwise throw `ScraperException("No items by XPath '%s' and no empty-list marker by XPath '%s' on page '%s'")`.

`SgScraper.parse()` uses it instead of `parsePage`. `parsePage` has no other callers and is removed. XPath evaluation errors stay wrapped in `ScraperException` as before; fetch errors keep their `HttpStatusException` / `IOException` cause, so `FailureType` still classifies them as `blocked` / `network`.

Alternative: check the placeholder in `SgScraper`. Rejected: every source would repeat the same logic, and the project context asks to keep new sources cheap.

### Placeholder selector in config

`site.stopgame.scraper.selector.empty: "//*[contains(@class, '_streams-list_')]//div[@class='empty']"`, injected with `@Value` like the other selectors, no default in code.

- Matches the class prefix, not the build hash (`11xp0_102`), so a frontend rebuild does not break it.
- Does not match the text "Нет запланированных стримов": a wording change is not a markup change. The `_streams-list_` container plus `div.empty` is specific enough.

### Required fields checked in `SgScraper`

`XpathScraper.getRequiredString(el, xpath)` works like `getString` but throws `ScraperException` on a blank value; the message names the XPath and the element's CSS path (`Element.cssSelector()`, e.g. `#w0 > div:nth-child(2)`), so it points at the broken event without passing a position around. In `parseStreamElement`:
- `id` and `name` are read with `getRequiredString`;
- `extractDate` wraps `DateTimeParseException` into `ScraperException` with the raw date/time text.

The exception propagates out of `parse()`, so one invalid event fails the whole page. The required field list is in code: which fields the processor cannot work without is a property of the processor, not of the site markup.

### No change in `SgProcessor`

Because `parse()` is the first step of `process()`, throwing from the scraper already gives "nothing saved, nothing sent, no export, no publish". The skipped publish is caught up by the next successful run (publishing compares with the remote file every run). `eventsFound` is not updated on a broken page, which matches the `service-metrics` rule for runs that fail before the page is scraped.

### Tests built from existing fixtures

Broken pages are derived in tests from existing fixtures by editing the parsed jsoup `Document` (remove `div.empty`, clear names, blank an id, replace a date), instead of adding near-copies of 600-line HTML files. The edit is next to the assertion, so each test shows exactly what is broken.

Alternative: new `*_broken.html` fixtures. Rejected for size and duplication; can be added later if a real broken page is captured.

## Risks / Trade-offs

- **Placeholder markup is outdated** (fixture is from April 2025) → a genuinely empty schedule is reported as `broken_page`, runs are skipped, stored SCHEDULED events are not canceled until the page has events again; then the usual transitions and notifications happen late. Mitigation: the `broken_page` alert fires; check the selector against the live site when the schedule is empty and fix it in config.
- **Long outage** → one error log per minute. Accepted; the alert is the escalation path.
- **Changes during an outage** are applied by the first valid run, with a delay. Accepted: a late correct notification is better than a false one.
- **A legitimate event without a name** would block the whole source. Considered unlikely on this site; the alert makes it visible.
