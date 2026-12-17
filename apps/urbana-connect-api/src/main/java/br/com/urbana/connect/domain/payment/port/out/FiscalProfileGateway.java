package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.FiscalProfile;

import java.util.Optional;

/** One durable fiscal identity per open order (the conversation holding it). */
public interface FiscalProfileGateway {
    Optional<FiscalProfile> findByConversationId(String conversationId);

    FiscalProfile save(FiscalProfile profile);

    void flagReview(String id);

    Optional<FiscalProfile> findPendingReview(String id);

    boolean pendingReview(String id);

    java.util.List<FiscalProfile> pendingReviews();

    boolean bindCustomer(FiscalProfile profile, boolean reviewed);
}
