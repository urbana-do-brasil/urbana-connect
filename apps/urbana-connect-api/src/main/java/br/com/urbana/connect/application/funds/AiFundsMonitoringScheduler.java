package br.com.urbana.connect.application.funds;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

/** Periodic read-only observation. Provider failures are contained by the service. */
public final class AiFundsMonitoringScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiFundsMonitoringScheduler.class);
    private final AiFundsMonitorService monitor;

    public AiFundsMonitoringScheduler(AiFundsMonitorService monitor) {
        this.monitor = Objects.requireNonNull(monitor, "monitor");
    }

    @Scheduled(fixedDelayString = "${urbana.ai-funds.poll-interval-ms:300000}",
            initialDelayString = "${urbana.ai-funds.initial-delay-ms:30000}")
    public void poll() {
        try {
            monitor.pollOnce();
        } catch (RuntimeException failure) {
            LOGGER.warn("ai_funds_scheduled_poll_failed failure={}",
                    failure.getClass().getSimpleName());
        }
    }
}
