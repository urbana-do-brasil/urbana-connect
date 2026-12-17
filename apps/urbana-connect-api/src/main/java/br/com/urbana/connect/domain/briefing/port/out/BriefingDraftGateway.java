package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.PhotoPublication;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
                                          BigDecimal ceilingMeters, String notes,
                                          Map<String, List<String>> answers, Instant now);

    /**
     * Conditional edit of a CHANGES_REQUESTED unit. The service has already
     * checked the explicitly released fields; the update also requires the
     * status and version read by the caller.
     */
    Optional<BriefingDraft> updateCorrectionContent(String id, long expectedVersion,
                                                    String environmentName, BigDecimal widthMeters,
                                                    BigDecimal lengthMeters, BigDecimal ceilingMeters,
                                                    String notes, Map<String, List<String>> answers,
                                                    Instant now);

    /**
     * Atomic DRAFT -> AWAITING_REVIEW transition, once per submission, only
     * when the caller validated the same content version.
     */
    Optional<BriefingDraft> submitForReview(String id, long expectedVersion, Instant now);

    /**
     * Atomic CHANGES_REQUESTED -> AWAITING_REVIEW transition for one new
     * revision. Returns empty when the unit was already resubmitted or
     * changed since the caller read it.
     */
    Optional<BriefingDraft> resubmitForReview(String id, long expectedVersion, Instant now);

    /** Atomic AWAITING_REVIEW -> APPROVED/CHANGES_REQUESTED transition. */
    Optional<BriefingDraft> recordReview(String id, String decision, String reviewerId,
                                         List<String> missingItems, List<String> correctionFields,
                                         List<String> correctionQuestionIds, Instant now);

    Optional<BriefingDraft> decidePublication(String id, long expectedVersion, PhotoPublication choice);

    /** Exact removal used only after a matching retention tombstone wins. */
    void deleteById(String id);
}
