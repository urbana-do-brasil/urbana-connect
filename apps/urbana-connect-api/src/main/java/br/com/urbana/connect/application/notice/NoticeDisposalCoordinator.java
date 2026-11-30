package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.briefing.port.out.BriefingContentDisposalListener;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;

/**
 * Narrow #79 -> #78 side effect. It cancels exact pending/claimed notices for
 * the disposing unit and erases only that unit's encrypted locator. SENDING and
 * UNKNOWN notices are left to their provider/operator reconciliation; the
 * retention eligibility gate remains the fail-closed authority.
 */
public final class NoticeDisposalCoordinator implements BriefingContentDisposalListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(NoticeDisposalCoordinator.class);

    private final OperationalNoticeService notices;
    private final BriefingLocatorVault locators;

    public NoticeDisposalCoordinator(OperationalNoticeService notices,
                                     BriefingLocatorVault locators) {
        this.notices = notices;
        this.locators = locators;
    }

    @Override
    public void onDisposing(String briefingId, String chargeId, String contractingUnitId,
                            Instant now) {
        try {
            notices.cancelOpenForUnit(chargeId, contractingUnitId,
                    OperationalNoticeService.BRIEFING_DISPOSING);
        } catch (RuntimeException failure) {
            LOGGER.warn("notice_cancellation_on_disposal_failed briefing={} reason={}",
                    briefingId, failure.getClass().getSimpleName());
        }
        try {
            locators.erase(chargeId, contractingUnitId);
        } catch (RuntimeException failure) {
            LOGGER.warn("locator_erasure_on_disposal_failed briefing={} reason={}",
                    briefingId, failure.getClass().getSimpleName());
        }
    }
}
