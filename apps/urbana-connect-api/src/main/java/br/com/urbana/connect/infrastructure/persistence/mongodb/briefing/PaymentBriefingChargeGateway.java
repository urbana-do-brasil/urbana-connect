package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingCharge;
import br.com.urbana.connect.domain.briefing.model.BriefingReleaseStatus;
import br.com.urbana.connect.domain.briefing.port.out.BriefingChargeGateway;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;

import java.util.Optional;

/**
 * Adapter from the existing charge/Asaas release boundary (#71 will generalize
 * it). The payment status remains authoritative; this class only projects it.
 */
public final class PaymentBriefingChargeGateway implements BriefingChargeGateway {
    private final PaymentChargeGateway charges;

    public PaymentBriefingChargeGateway(PaymentChargeGateway charges) {
        this.charges = charges;
    }

    @Override
    public Optional<BriefingCharge> findByTokenHash(String tokenHash) {
        return charges.findByBriefingTokenHash(tokenHash).map(this::toDomain);
    }

    @Override
    public Optional<BriefingCharge> findByChargeId(String chargeId) {
        return charges.findById(chargeId).map(this::toDomain);
    }

    private BriefingCharge toDomain(PaymentCharge charge) {
        return new BriefingCharge(charge.id(), charge.contractingUnitId(), charge.conversationId(),
                charge.contactId(), charge.serviceType(), releaseStatus(charge.status()));
    }

    private static BriefingReleaseStatus releaseStatus(PaymentChargeStatus status) {
        return switch (status) {
            case RELEASED -> BriefingReleaseStatus.RELEASED;
            case PAID_REVIEW_REQUIRED, PAID_ON_SUPERSEDED -> BriefingReleaseStatus.REVIEW_REQUIRED;
            case AWAITING_PAYMENT -> BriefingReleaseStatus.AWAITING_PAYMENT;
            case PENDING_CREATION, CREATION_FAILED, SUPERSEDED -> BriefingReleaseStatus.NOT_RELEASED;
        };
    }
}
