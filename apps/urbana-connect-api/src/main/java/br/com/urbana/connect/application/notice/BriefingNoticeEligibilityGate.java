package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;

import java.util.Objects;
import java.util.Optional;

/**
 * Cross-slice eligibility for a pending notice. The retention tombstone is
 * checked first so a DISPOSING/DISPOSED unit never reaches the encrypted
 * locator vault or the calendar link. Correction and approval notices are then
 * checked against the current durable revision/status.
 */
public final class BriefingNoticeEligibilityGate implements NoticeEligibilityGate {
    private static final String DISPOSING = "BRIEFING_DISPOSING";
    private static final String DISPOSED = "BRIEFING_DISPOSED";
    private static final String MISSING = "STALE_CORRECTION_MISSING";
    private static final String STALE_REVISION = "STALE_CORRECTION_REVISION";
    private static final String STALE_STATUS = "STALE_CORRECTION_STATUS";
    private static final String STALE_UNIT = "STALE_CORRECTION_UNIT";
    private static final String STALE_APPROVAL = "STALE_BRIEFING_APPROVAL";
    private static final String UNAVAILABLE = "ELIGIBILITY_CHECK_UNAVAILABLE";

    private final BriefingRetentionGateway retentions;
    private final BriefingDraftGateway drafts;
    private final ApprovedBriefingReader approvedBriefings;

    public BriefingNoticeEligibilityGate(BriefingRetentionGateway retentions,
                                         BriefingDraftGateway drafts,
                                         ApprovedBriefingReader approvedBriefings) {
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.approvedBriefings = approvedBriefings;
    }

    @Override
    public Optional<String> suppressionReason(OperationalNotice notice) {
        Optional<String> retention = retentionBlock(notice);
        if (retention.isPresent()) {
            return retention;
        }
        return switch (notice.kind()) {
            case PAYMENT_APPROVED -> Optional.empty();
            case CORRECTION_REQUESTED -> correctionBlock(notice);
            case BRIEFING_APPROVED -> approvalBlock(notice);
        };
    }

    private Optional<String> retentionBlock(OperationalNotice notice) {
        Optional<BriefingRetention> byUnit = retentions
                .findByContractingUnitId(notice.contractingUnitId());
        Optional<String> unitBlock = byUnit.flatMap(this::blockReason);
        if (unitBlock.isPresent()) {
            return unitBlock;
        }
        if (notice.briefingId() == null) {
            return Optional.empty();
        }
        return retentions.findByBriefingId(notice.briefingId()).flatMap(this::blockReason);
    }

    private Optional<String> blockReason(BriefingRetention retention) {
        if (retention.isDisposed()) {
            return Optional.of(DISPOSED);
        }
        if (retention.isDisposing()) {
            return Optional.of(DISPOSING);
        }
        return Optional.empty();
    }

    private Optional<String> correctionBlock(OperationalNotice notice) {
        if (notice.briefingId() == null) {
            return Optional.of(MISSING);
        }
        BriefingDraft draft = drafts.findById(notice.briefingId()).orElse(null);
        if (draft == null) {
            return Optional.of(MISSING);
        }
        if (!draft.contractingUnitId().equals(notice.contractingUnitId())) {
            return Optional.of(STALE_UNIT);
        }
        if (draft.revision() != notice.briefingRevision()) {
            return Optional.of(STALE_REVISION);
        }
        if (!draft.isChangesRequested()) {
            return Optional.of(STALE_STATUS);
        }
        return Optional.empty();
    }

    private Optional<String> approvalBlock(OperationalNotice notice) {
        if (approvedBriefings == null || notice.briefingId() == null) {
            return Optional.of(UNAVAILABLE);
        }
        return approvedBriefings.isApprovedAtRevision(notice.briefingId(),
                notice.briefingRevision()) ? Optional.empty() : Optional.of(STALE_APPROVAL);
    }
}
