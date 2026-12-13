# Design

## Context

- `build.gradle` sets `version = gitVersion()` (palantir git-version), i.e. `git describe --tags --always --first-parent`: `v2.1.0` on a tagged commit, `v2.1.0-rc2-3-gabc1234` past a tag, with `.dirty` on an unclean tree. `release.yml` builds the jar on a tag push from a clean checkout, so images get the bare tag.
- The jar does not carry this version at runtime today: there is no build info.
- `BotMetrics` owns the bot's meters under the `sched_alert.` prefix; common tags `application` and `env` come from `management.metrics.tags`.
- The Prometheus registry is Micrometer 1.15 (Spring Boot 3.5). Its `PrometheusMeterRegistry` exports a gauge whose name ends in `.info` as the OpenMetrics `info` type: series name `<name>_info`, value 1, labels from the tags (the same path as Micrometer's own `jvm.info`). The classic text format has no info type and shows the same series as `gauge`; Prometheus asks for OpenMetrics by default.

## Goals / Non-Goals

**Goals:**
- The version tag of the running jar is visible as a label in Prometheus, usable for a Grafana deploy annotation and a "current version" panel.
- A missing version never prevents startup, but cannot silently reach a release build.

**Non-Goals:**
- Commit hash or build time labels.
- Restart annotations (a restart of the same version is not a deploy; `process_start_time_seconds` already covers restarts).

## Decisions

### Version source: Spring Boot build info
Add `springBoot { buildInfo { excludes = ['time'] } }`. Gradle writes `META-INF/build-info.properties` with `project.version` and Spring Boot creates a `BuildProperties` bean. `time` is excluded so the task stays up to date between builds; nothing needs it.

Alternatives: a custom `version.properties` resource filtered by Gradle (re-implements build info); reading `Implementation-Version` from the jar manifest (absent when running from classes in tests and IDE).

### Metric name and type: `sched_alert.build.info`
Prometheus convention for "what is running" is an `*_info` / `*_build_info` series with value 1 and the data in labels. The project prefix keeps it next to the other bot metrics: `sched_alert_build_info`. Ending the Micrometer name in `.info` makes the registry export it as the `info` type, the type this kind of series is meant to have.

Alternative: a plain gauge without the `.info` suffix (`app.build`) — works, but deviates from the naming convention and is exported as `gauge`.

### Fallback: `unknown`, guarded by a test
The binder takes `ObjectProvider<BuildProperties>` and uses the constant `UNKNOWN_VERSION = "unknown"` when there is no bean. Failing startup over a convenience metric is too strict; omitting the series hides the problem in Grafana, while `version="unknown"` is visible and queryable. A test checks that the build produces build info with a real version, so removing `buildInfo()` fails the build instead of reaching a stand.

### Placement: separate `BuildInfoMetrics` configuration
A `@Configuration` in `monitoring` with a `MeterBinder` bean. It has nothing to share with `BotMetrics` (no recording, no per-source state), and a `MeterBinder` is the Spring Boot way to register a fixed meter once the registry is ready. The name constant lives in `BotMetrics` with the others.

### Grafana annotation from the metric, not pushed
Annotation query on the Prometheus data source:

```promql
sched_alert_build_info{env="prod"} unless sched_alert_build_info{env="prod"} offset 2m
```

It returns the series only during the first minutes after a new `version` appears; title `{{version}}`. Pushing annotations through the Grafana API would be more precise but needs a deploy hook and a Grafana token; deploys are manual.

## Risks / Trade-offs

- [The release workflow checks out without tags, so `gitVersion()` falls back to a commit hash] → the version is checked on the test stand with the first RC (`sched_alert_build_info` shows `v…-rcN`); fix the checkout (`fetch-depth: 0`) only if it does not.
- [An outage longer than the Prometheus staleness window (5 min) and a restart of the same version also produce an annotation] → accepted: rare, and the outage itself is worth marking.
- [Local builds report versions like `v2.1.0-rc2-3-gabc1234.dirty`] → only `env="local"`, never on a stand.

## Migration Plan

No data or config migration. Rollback: deploy the previous image; the series disappears.
