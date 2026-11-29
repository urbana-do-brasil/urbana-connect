package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.reception.model.ReceptionConversation;

/**
 * Pre-charge business gate. Fiscal collection implements it today; the minors
 * consent term must be added to the same readiness check before payment when
 * that recorte lands. A gate must fail closed, never authorize a charge.
 */
public interface PaymentReadinessGate {
    void requireReady(ReceptionConversation conversation);
}
