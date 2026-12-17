package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.time.Clock;
import java.util.List;

public record FiscalReviewService(FiscalProfileGateway profiles, FiscalDataService fiscal,
                                  AsaasPaymentGateway asaas, ReceptionConversationGateway conversations,
                                  ReceptionTurnCoordinator turns, FiscalReleaseNotice notice, Clock clock) {
    public record Pending(String profileId, String maskedTaxId) {}

    public List<Pending> pending() {
        return profiles.pendingReviews().stream().map(p -> new Pending(p.id(), p.maskedTaxId())).toList();
    }

    private FiscalProfile requirePending(String id) {
        return profiles.pendingReviews().stream().filter(p -> p.id().equals(id))
                .findFirst().orElseThrow(Conflict::new);
    }

    public List<String> candidates(String id) {
        return asaas.matchingCustomerIds(requirePending(id).taxId());
    }

    public FiscalReleaseNotice.Status release(String id, String customerId) {
        FiscalProfile profile = requirePending(id);
        if (customerId == null || !asaas.matchingCustomerIds(profile.taxId()).contains(customerId)) {
            throw new Conflict();
        }
        return turns.serialize(profile.contactId(), () -> {
            var conversation = conversations.findByContactId(profile.contactId())
                    .filter(c -> c.id().equals(profile.conversationId()))
                    .filter(c -> c.paymentStatus() == PaymentStatus.NOT_STARTED)
                    .orElseThrow(Conflict::new);
            fiscal.requireTermsAccepted(conversation);
            if (!profiles.bindCustomer(profile.withAsaasCustomer(customerId, clock.instant()), true)) {
                throw new Conflict();
            }
            return notice.send(profile);
        });
    }

    public static final class Conflict extends RuntimeException {}
}
