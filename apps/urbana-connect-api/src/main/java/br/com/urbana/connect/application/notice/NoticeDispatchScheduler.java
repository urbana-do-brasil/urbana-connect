package br.com.urbana.connect.application.notice;

import org.springframework.scheduling.annotation.Scheduled;

/** Periodic retry of waiting notices; it never generates new notice kinds. */
public final class NoticeDispatchScheduler {
    private final OperationalNoticeService notices;

    public NoticeDispatchScheduler(OperationalNoticeService notices) {
        this.notices = notices;
    }

    @Scheduled(fixedDelayString = "${urbana.notices.reconcile-interval-ms:15000}",
            initialDelayString = "${urbana.notices.initial-delay-ms:5000}")
    public void reconcile() {
        notices.dispatchPending();
    }
}
