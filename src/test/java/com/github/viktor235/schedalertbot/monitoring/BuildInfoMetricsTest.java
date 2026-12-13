package com.github.viktor235.schedalertbot.monitoring;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.IOException;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class BuildInfoMetricsTest {

    @Test
    void version_thenExposedAsInfo() {
        Properties props = new Properties();
        props.setProperty("version", "v2.1.0");
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

        BuildInfoMetrics.binder(new BuildProperties(props)).bindTo(registry);

        assertThat(registry.scrape())
                .contains("sched_alert_build_info{version=\"v2.1.0\"} 1");
        // Prometheus scrapes OpenMetrics by default, the only format with the info type
        assertThat(registry.scrape("application/openmetrics-text; version=1.0.0; charset=utf-8")).contains(
                "# TYPE sched_alert_build info",
                "sched_alert_build_info{version=\"v2.1.0\"} 1");
    }

    @Test
    void noBuildProperties_thenUnknownVersion() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

        BuildInfoMetrics.binder(null).bindTo(registry);

        assertThat(registry.scrape())
                .contains("sched_alert_build_info{version=\"" + BuildInfoMetrics.UNKNOWN_VERSION + "\"} 1");
    }

    /**
     * Guards the Gradle build: without build info every stand would report an unknown version
     */
    @Test
    void build_thenBuildInfoHasVersion() throws IOException {
        Properties buildInfo = PropertiesLoaderUtils.loadProperties(
                new ClassPathResource("META-INF/build-info.properties"));

        assertThat(buildInfo.getProperty("build.version"))
                .isNotBlank()
                .isNotEqualTo(BuildInfoMetrics.UNKNOWN_VERSION);
    }
}
