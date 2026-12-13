# Tasks

## 1. Build info

- [ ] 1.1 Add `springBoot { buildInfo { excludes = ['time'] } }` to `build.gradle`; verify `./gradlew bootBuildInfo` writes `build/resources/main/META-INF/build-info.properties` with `build.version` equal to `./gradlew -q properties | grep ^version`
- [ ] 1.2 Add a test that loads `META-INF/build-info.properties` from the test classpath and asserts `build.version` is present and not `unknown`; verify it fails when `buildInfo()` is removed and passes with it

## 2. Metric

- [ ] 2.1 Add `BUILD_INFO = "sched_alert.build.info"` and `TAG_VERSION = "version"` to `BotMetrics`, and a `@Configuration` `BuildInfoMetrics` in `monitoring` with a `MeterBinder` bean that registers a gauge with value 1 and tag `version` from `ObjectProvider<BuildProperties>`, falling back to the constant `UNKNOWN_VERSION = "unknown"`
- [ ] 2.2 Test `BuildInfoMetrics` with a `PrometheusMeterRegistry`: with `BuildProperties` of version `v2.1.0` the scrape contains `# TYPE sched_alert_build_info info` and `sched_alert_build_info{version="v2.1.0"} 1`; without `BuildProperties` it contains `version="unknown"` and binding does not throw
- [ ] 2.3 README, Monitoring section: list `sched_alert_build_info`; add the Grafana deploy annotation query (`sched_alert_build_info{env="prod"} unless sched_alert_build_info{env="prod"} offset 2m`, title `{{version}}`) and a "current version" panel / `* on(application, env) group_left(version) sched_alert_build_info` join example; verify the queries match the metric name from 2.2

## 3. Verification

- [ ] 3.1 Run `./gradlew test`; all tests pass
- [ ] 3.2 Run the app locally and check `/actuator/prometheus` contains `sched_alert_build_info{application="sched-alert-bot",env="local",version="…"} 1` with the Gradle version

## Workflow follow-up

- On the first RC on the test stand, check `sched_alert_build_info` has `version="vX.Y.Z-rcN"` (not a commit hash); otherwise set `fetch-depth: 0` in `release.yml` checkout.
- Archive the change in the same branch before merge.
