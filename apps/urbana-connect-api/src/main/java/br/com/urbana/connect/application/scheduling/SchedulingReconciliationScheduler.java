package br.com.urbana.connect.application.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

/**
 * Periodic reconciliation of approved briefings. It materializes missing
 * handoffs and retries queued deliveries through the same pause/window gates.
 * A failed tick never changes a human approval.
 */
public final class SchedulingReconciliationScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(SchedulingReconciliationScheduler.class);
    private final SchedulingHandoffService service;

    public SchedulingReconciliationScheduler(SchedulingHandoffService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @Scheduled(fixedDelayString = "${urbana.scheduling.reconcile-interval:15s}",
            initialDelayString = "${urbana.scheduling.initial-delay:5s}")
    public void reconcile() {
        try {
            service.reconcileApproved();
        } catch (RuntimeException failure) {
            LOGGER.warn("scheduling_reconciliation_failed failure={}",
                    failure.getClass().getSimpleName());
        }
    }
}
