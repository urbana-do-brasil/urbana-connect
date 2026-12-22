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

    java.util.List<FiscalProfile> pendingReviews();

    boolean bindCustomer(FiscalProfile profile, boolean reviewed);
}
