# Spec Delta

## ADDED Requirements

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
