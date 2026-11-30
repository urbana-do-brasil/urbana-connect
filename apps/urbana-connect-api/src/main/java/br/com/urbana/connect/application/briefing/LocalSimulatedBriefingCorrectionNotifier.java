package br.com.urbana.connect.application.briefing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Local-only simulator for the customer correction notice. It records a
 * bounded, in-memory list so the demonstration and integration tests can
 * inspect the exact observable output. It never calls WhatsApp and is never
 * exposed by an HTTP endpoint. The operational log line contains only the
 * opaque briefing reference and revision, never the customer path, guidance
 * or any briefing content.
 */
public final class LocalSimulatedBriefingCorrectionNotifier implements BriefingCorrectionNotifier {
    private static final Logger LOGGER =
            LoggerFactory.getLogger(LocalSimulatedBriefingCorrectionNotifier.class);
    private static final int MAX_NOTICES = 100;

    private final Deque<BriefingCorrectionNotice> notices = new ArrayDeque<>();

    @Override
    public void notifyCorrectionRequested(BriefingCorrectionNotice notice) {
        synchronized (notices) {
            notices.addLast(notice);
            while (notices.size() > MAX_NOTICES) {
                notices.removeFirst();
            }
        }
        LOGGER.info("Simulated briefing correction notice recorded for briefing {} revision {}",
                notice.briefingId(), notice.revision());
    }

    public List<BriefingCorrectionNotice> notices() {
        synchronized (notices) {
            return List.copyOf(notices);
        }
    }

    public void clear() {
        synchronized (notices) {
            notices.clear();
        }
    }
}
