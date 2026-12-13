# Tasks

## 1. Empty schedule vs. broken page

- [ ] 1.1 Add `XpathScraper.parseList(url, itemXpath, emptyXpath)`: fetch once, return items; if none, return an empty list when `emptyXpath` matches, otherwise throw `ScraperException`. Remove `XpathScraper.parsePage` and update the comment in `FailureTypeTest` that mentions it. Verify: code compiles, `FailureTypeTest` passes.
- [ ] 1.2 Add `site.stopgame.scraper.selector.empty: "//*[contains(@class, '_streams-list_')]//div[@class='empty']"` to `application.yml` and inject it in `SgScraper`; switch `SgScraper.parse()` to `parseList`. Verify: `SgScraperTest` `NO_EVENTS` case still returns an empty list.
- [ ] 1.3 `SgScraperTest`: `no-events.html` with `div.empty` removed throws `ScraperException`; `a-b-c.html` with a placeholder selector that matches nothing still parses three events. Verify: tests pass.

## 2. Required fields and date

- [ ] 2.1 In `SgScraper.parseStreamElement`, throw `ScraperException` for a blank `id` or `name`, naming the field, selector and element position; remove the `//TODO check required fields`. Verify: tests in 2.3.
- [ ] 2.2 Wrap `DateTimeParseException` from `extractDate` into `ScraperException` with the raw date/time text. Verify: tests in 2.3.
- [ ] 2.3 `SgScraperTest`, built by editing the parsed `a-b-c.html` document: all names empty → `ScraperException`; one id empty → `ScraperException`; one date replaced with unparseable text → `ScraperException`; participants and description removed from an event → parses normally. Verify: tests pass.

## 3. Processing on a broken page

- [ ] 3.1 `SgIntegrationTest`: seed SCHEDULED and LIVE events (`a_live-b-c-seed.json`), run on `no-events.html` without `div.empty` → `ScraperException` from the scheduler, database unchanged, no Telegram message, calendar file untouched, publisher not called, run counted as `result="broken_page"`. Verify: test passes.
- [ ] 3.2 `SgIntegrationTest`: same seed, run on `a-b-c.html` with every name emptied → same expectations as 3.1. Verify: test passes.
- [ ] 3.3 `SgIntegrationTest`: broken run followed by a run on the page that matches the seed → nothing saved, nothing sent; broken run followed by `b-c.html` → event a gets its usual transition and notification. Verify: test passes.
- [ ] 3.4 `SgIntegrationTest` / `FailureTypeTest`: a run failing on an unparseable date is counted as `broken_page`, not `internal`. Verify: test passes.

## 4. Docs and verification

- [ ] 4.1 Mention the `selector.empty` property and what a `broken_page` run means in the README section on configuration / monitoring, if such a section lists the selectors or run results. Verify: README reviewed.
- [ ] 4.2 Run `./gradlew test`. Verify: build succeeds, all tests green.

## Workflow follow-up

- Event status transitions and notifications do not change, so the Mermaid diagrams in `## Overview` of `event-lifecycle` and `event-notifications` need no update; re-check at archive.
- Check the placeholder against the live site the next time the stopgame schedule is empty.
- Archive with `/opsx:archive` in the work branch before merge.
