package br.com.urbana.connect.application.briefing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

/**
 * Default-off destructive scheduler. It only retries durable pending
 * dispositions and starts expiries whose support period already ended; holds
 * and cancellation reviews remain blocking. The working context of this ticket
 * never enables it.
 */
public final class RetentionDisposalScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(RetentionDisposalScheduler.class);
    private final BriefingRetentionService service;

    public RetentionDisposalScheduler(BriefingRetentionService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @Scheduled(fixedDelayString = "${urbana.briefing.retention.reconcile-interval:1h}",
            initialDelayString = "${urbana.briefing.retention.initial-delay:1m}")
    public void reconcile() {
        try {
            service.reconcileDue();
        } catch (RuntimeException failure) {
            LOGGER.warn("briefing_retention_scheduler_failed reason={}",
                    failure.getClass().getSimpleName());
        }
    }
}
