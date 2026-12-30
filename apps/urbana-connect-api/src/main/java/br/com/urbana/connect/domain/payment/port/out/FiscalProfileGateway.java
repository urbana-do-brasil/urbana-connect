package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.FiscalProfile;

import java.util.Optional;

/** One durable fiscal identity per open order (the conversation holding it). */
public interface FiscalProfileGateway {
    Optional<FiscalProfile> findByConversationId(String conversationId);

    FiscalProfile save(FiscalProfile profile);

    /** Updates only the mutable contact phone, preserving fiscal review state. */
    boolean updatePhone(String profileId, String phone, java.time.Instant now);

    void flagReview(String id);

    Optional<FiscalProfile> findPendingReview(String id);

    boolean pendingReview(String id);

    /** True only when finance explicitly chose and released the bound customer. */
    boolean reviewedByFinance(String id);

    /**
     * Reads the finance-reviewed profile and its chosen customer binding from
     * the same durable snapshot so a stale caller can be rejected before any
     * provider call when the binding changed meanwhile.
     */
    Optional<FiscalProfile> findReviewedByFinance(String id);

    java.util.List<FiscalProfile> pendingReviews();

    /**
     * Reopens finance review for an automatically bound customer that can no
     * longer be verified. Clears only the unreviewed binding matching the
     * expected provider id; returns false when the profile changed meanwhile.
     */
    boolean reopenReview(String id, String expectedCustomerId, java.time.Instant now);

    boolean bindCustomer(FiscalProfile profile, boolean reviewed);
}
