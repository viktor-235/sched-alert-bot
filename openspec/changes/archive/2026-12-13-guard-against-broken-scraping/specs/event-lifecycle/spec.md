## ADDED Requirements

### Requirement: Empty schedule recognized by its placeholder
A page on which no event is found SHALL be accepted as an empty schedule only if it shows the site's empty-schedule placeholder. Otherwise the page SHALL be treated as broken. The placeholder SHALL be checked only when no event is found.

#### Scenario: Empty schedule
- **WHEN** the page has no events and shows the empty-schedule placeholder, and stored events are SCHEDULED and LIVE
- **THEN** the run completes as today: the SCHEDULED events become CANCELED or FINISHED by their date, the LIVE events become FINISHED

#### Scenario: Event selector no longer matches
- **WHEN** the page loads, no event is found, and the placeholder is not on the page
- **THEN** the page is treated as broken

#### Scenario: Events present, placeholder markup changed
- **WHEN** the page has events and the placeholder selector matches nothing
- **THEN** the events are processed normally

### Requirement: Required event fields
Every event on the page SHALL have a non-blank id and a non-blank name, and every event that is not live SHALL have a date and time that can be parsed. If any event on the page fails this, the whole page SHALL be treated as broken; no event of that page SHALL be processed.

#### Scenario: Name selector no longer matches
- **WHEN** the page has three events and the name of each is empty
- **THEN** the page is treated as broken

#### Scenario: One event without id
- **WHEN** one of three events on the page has an empty id
- **THEN** the page is treated as broken and the other two events are not processed either

#### Scenario: Unparseable date
- **WHEN** an event that is not live has a date that cannot be parsed
- **THEN** the page is treated as broken

#### Scenario: Optional fields empty
- **WHEN** an event has an id, a name and a valid date, and no participants, description or image
- **THEN** the event is processed normally

### Requirement: Broken page changes nothing
A run on a broken page SHALL fail without changing any stored event, without sending any notification, and without exporting or publishing the calendar. The failure SHALL be logged and classified as `broken_page`, and the next scheduled run SHALL execute as usual.

#### Scenario: Stored events survive a broken page
- **WHEN** stored events are SCHEDULED and LIVE and the page is broken
- **THEN** every stored event keeps its status, dates and fields, and no Telegram message is sent

#### Scenario: Recovery on the next run
- **WHEN** a run on a broken page is followed by a run on a valid page with the same events as before the outage
- **THEN** the second run saves nothing and sends nothing

#### Scenario: Changes during the outage
- **WHEN** a SCHEDULED event disappears from the site while the page is broken, and the next valid page no longer has it
- **THEN** that valid run applies the transition as usual (CANCELED or FINISHED by its date) with the usual notification
