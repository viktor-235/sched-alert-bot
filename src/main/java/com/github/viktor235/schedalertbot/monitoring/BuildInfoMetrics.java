package com.github.viktor235.schedalertbot.monitoring;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Exposes the version of the running jar, e.g. for deploy annotations in Grafana
 */
@Configuration
public class BuildInfoMetrics {

    /**
     * Version label when the jar has no build info, e.g. a run from the IDE
     */
    public static final String UNKNOWN_VERSION = "unknown";

    @Bean
    MeterBinder buildInfoMeter(ObjectProvider<BuildProperties> buildProperties) {
        return binder(buildProperties.getIfAvailable());
    }

    static MeterBinder binder(BuildProperties buildProperties) {
        String version = buildProperties != null && buildProperties.getVersion() != null
                ? buildProperties.getVersion()
                : UNKNOWN_VERSION;
        return registry -> Gauge.builder(BotMetrics.BUILD_INFO, () -> 1)
                .description("Version of the running application")
                .tag(BotMetrics.TAG_VERSION, version)
                .register(registry);
    }
}
