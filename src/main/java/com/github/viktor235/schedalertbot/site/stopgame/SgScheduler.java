package com.github.viktor235.schedalertbot.site.stopgame;

import com.github.viktor235.schedalertbot.monitoring.BotMetrics;
import com.github.viktor235.schedalertbot.monitoring.SourceRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class SgScheduler {

    private final SgProcessor processor;
    private final SourceRunner runner;

    public SgScheduler(SgProcessor processor, SourceRunner runner, BotMetrics metrics) {
        this.processor = processor;
        this.runner = runner;
        metrics.registerSource(SgCalendarConfig.SITE_KEY);
    }

    @Scheduled(cron = "${site.stopgame.scheduler.cron}")
    public void performProcessing() {
        log.debug("Performing scheduled processing for Stopgame");
        runner.run(SgCalendarConfig.SITE_KEY, processor::process);
    }
}
