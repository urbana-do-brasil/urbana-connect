package br.com.urbana.connect.domain.minorsconsent.port.out;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentDecision;

/**
 * Reusable charge gate. Payment code must call this before creating a provider
 * charge for a unit whose environment is intended for a minor. It deliberately
 * has no dependency on the checkout classes; see
 * {@code docs/consentimento-menores-mvp.md} for the integration point.
 */
public interface MinorConsentGate {
    MinorConsentDecision requireAccepted(String contractingUnitId, long orderRevision);
}
