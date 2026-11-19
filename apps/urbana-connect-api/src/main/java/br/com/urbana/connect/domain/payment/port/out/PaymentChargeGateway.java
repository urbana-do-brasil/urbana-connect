package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.PaymentCharge;

import java.time.Instant;
import java.util.Optional;

public interface PaymentChargeGateway {
    Optional<PaymentCharge> findById(String id);

    Optional<PaymentCharge> findByIdempotencyKey(String idempotencyKey);

    Optional<PaymentCharge> findCurrentByContractingUnitId(String contractingUnitId);

    Optional<PaymentCharge> findByProviderChargeId(String providerChargeId);

    Optional<PaymentCharge> findByBriefingTokenHash(String briefingTokenHash);

    java.util.List<PaymentCharge> findByConversationId(String conversationId);

    PaymentCharge create(PaymentCharge charge);

    PaymentCharge save(PaymentCharge charge);

    /** Atomic first-writer release; returns false when another event already released it. */
    boolean markReleased(String chargeId, String providerStatus, Instant now);
}
