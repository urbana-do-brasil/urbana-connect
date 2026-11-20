package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BriefingDraftGateway {
    Optional<BriefingDraft> findById(String id);

    Optional<BriefingDraft> findByContractingUnitId(String contractingUnitId);

    List<BriefingDraft> findAwaitingReviewByArchitectId(String architectId);

    BriefingDraft create(BriefingDraft draft);

    /**
     * Conditional edit of a DRAFT only. Returns empty when the unit was
     * submitted or otherwise changed since the caller read it.
     */
    Optional<BriefingDraft> updateContent(String id, long expectedVersion, String environmentName,
                                          BigDecimal widthMeters, BigDecimal lengthMeters,
                                          BigDecimal ceilingMeters, String notes, Instant now);

    /**
     * Atomic DRAFT -> AWAITING_REVIEW transition, once per submission, only
     * when the caller validated the same content version.
     */
    Optional<BriefingDraft> submitForReview(String id, long expectedVersion, Instant now);

    /** Atomic AWAITING_REVIEW -> APPROVED/CHANGES_REQUESTED transition. */
    Optional<BriefingDraft> recordReview(String id, String decision, String reviewerId,
                                         List<String> missingItems, Instant now);
}
