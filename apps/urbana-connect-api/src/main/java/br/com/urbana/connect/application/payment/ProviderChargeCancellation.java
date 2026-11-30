package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;

final class ProviderChargeCancellation {
    private ProviderChargeCancellation() {
    }

    static void cancel(AsaasPaymentGateway asaas, String providerId, String billingType) {
        switch (PaymentMethod.from(billingType)) {
            case PIX -> asaas.cancelCharge(providerId);
            case CREDIT_CARD -> asaas.cancelCheckout(providerId);
        }
    }
}
