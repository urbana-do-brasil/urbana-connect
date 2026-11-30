package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentDecision;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;

import java.util.Objects;
import java.util.Optional;

/**
 * Fail-closed charge gate. It verifies the tombstone before the acceptance, so
 * an expunged unit can never be charged from a restored or forwarded page, and
 * it rejects an acceptance from another order revision or an older term hash.
 */
public final class MinorConsentGateService implements MinorConsentGate {
    private final MinorConsentAcceptanceGateway acceptances;
    private final BriefingRetentionGateway retentions;
    private final MinorConsentTermsCatalog terms;

    public MinorConsentGateService(MinorConsentAcceptanceGateway acceptances,
                                   BriefingRetentionGateway retentions,
                                   MinorConsentTermsCatalog terms) {
        this.acceptances = Objects.requireNonNull(acceptances, "acceptances");
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.terms = Objects.requireNonNull(terms, "terms");
    }

    @Override
    public MinorConsentDecision requireAccepted(String contractingUnitId, long orderRevision) {
        if (contractingUnitId == null || contractingUnitId.isBlank()) {
            throw new IllegalArgumentException("contractingUnitId must not be blank");
        }
        if (orderRevision < 0) {
            throw new IllegalArgumentException("orderRevision must be non-negative");
        }
        if (retentions.findByContractingUnitId(contractingUnitId)
                .map(retention -> retention.blocksContentAccess())
                .orElse(false)) {
            throw MinorConsentException.purged();
        }
        Optional<MinorConsentAcceptance> exact = acceptances
                .findByContractingUnitIdAndOrderRevision(contractingUnitId, orderRevision);
        if (exact.isEmpty()) {
            Optional<MinorConsentAcceptance> latest = acceptances
                    .findLatestByContractingUnitId(contractingUnitId);
            if (latest.isPresent() && latest.orElseThrow().orderRevision() != orderRevision) {
                throw MinorConsentException.staleRevision();
            }
            throw MinorConsentException.required();
        }
        MinorConsentAcceptance acceptance = exact.orElseThrow();
        MinorConsentTerms current = terms.current();
        if (!current.hash().equals(acceptance.termsHash())) {
            throw MinorConsentException.termsStale();
        }
        return MinorConsentDecision.from(acceptance);
    }
}
