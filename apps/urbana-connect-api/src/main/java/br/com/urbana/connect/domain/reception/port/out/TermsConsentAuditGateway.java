package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;

import java.util.Optional;

public interface TermsConsentAuditGateway {
    Optional<TermsConsentAudit> findByPresentationId(String presentationId);
    Optional<TermsConsentAudit> findPresented(String conversationId, String contractingUnitId);
    TermsConsentAudit savePresentationIfAbsent(TermsConsentAudit audit);
    TermsConsentAudit acceptIfPresented(String presentationId, String acceptanceEventId,
                                        String acceptanceMessageId, String acceptanceTextExact,
                                        long conversationVersion, java.time.Instant acceptedAt);

    /**
     * Latest accepted evidence for one unit. Implementations that cannot rank
     * durable evidence may keep the empty default; callers then rely on the
     * presentation id they already resolved.
     */
    default Optional<TermsConsentAudit> findLatestAccepted(String conversationId,
                                                           String contractingUnitId) {
        return Optional.empty();
    }
}
