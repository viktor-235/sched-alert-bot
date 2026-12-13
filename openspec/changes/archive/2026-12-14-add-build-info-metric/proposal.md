# Proposal

## Why

The external Grafana cannot tell which version of the bot is running or when a new one was deployed, so a change in a metric cannot be matched to the release that caused it. Deploys are manual `docker compose` runs on the test and prod stands, so there is no deploy hook to send an event from; the running application itself has to report its version.

## What Changes

- Expose a build info metric with value 1 and a `version` label holding the application version (the release tag the jar was built from, e.g. `v2.1.0` or `v2.1.0-rc1`, the same as the Docker image tag), together with the existing `application` and `env` labels.
- When the version is not known (a build without build info, e.g. a run from the IDE), the label is `unknown` instead of the application failing to start.
- README, Monitoring section: Grafana recipes for a deploy annotation built from this metric and for showing the running version on a dashboard.
- No change to event processing; no event statuses (new, changed, live, finished, canceled, returned) and no Telegram users or messages are affected.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `service-metrics`: adds a requirement for the build info metric.

## Impact

- Build: Gradle generates build info for the jar (`build.gradle`).
- Code: a new meter in the `monitoring` package.
- Monitoring: a new series `sched_alert_build_info` at `/actuator/prometheus`; no new configuration properties or environment variables.
- Out of scope: a commit hash label; pushing deploy annotations to the Grafana API from CI or deploy scripts.
