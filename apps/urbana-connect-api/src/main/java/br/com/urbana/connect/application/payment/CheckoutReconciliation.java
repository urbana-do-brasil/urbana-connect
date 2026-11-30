package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;

import java.util.List;

final class CheckoutReconciliation {
    static final String ACTIVATION_NOT_CONFIRMED = "PROVIDER_ACTIVATION_NOT_CONFIRMED";

    private CheckoutReconciliation() {
    }

    static void requireResolved(List<PaymentCharge> units, List<JointCharge> jointCharges) {
        if (units.stream().anyMatch(CheckoutReconciliation::unresolved)
                || jointCharges.stream().anyMatch(CheckoutReconciliation::unresolved)) {
            throw new IllegalStateException(
                    "an earlier checkout must be reconciled before changing or charging the order");
        }
    }

    private static boolean unresolved(PaymentCharge charge) {
        return switch (charge.status()) {
            case PENDING_CREATION, CREATION_FAILED, PAID_REVIEW_REQUIRED -> true;
            case AWAITING_PAYMENT, RELEASED -> !charge.current();
            case SUPERSEDED, PAID_ON_SUPERSEDED -> false;
        };
    }

    private static boolean unresolved(JointCharge charge) {
        return switch (charge.status()) {
            case PENDING_CREATION, CREATION_FAILED, REVIEW_REQUIRED -> true;
            case AWAITING_PAYMENT, RELEASED -> !charge.current();
            case PAID_ON_SUPERSEDED -> "PAYMENT_ON_BLOCKED_CHARGE".equals(charge.reviewReason());
            case SUPERSEDED -> false;
        };
    }
}
