package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;

import java.util.List;

/** Default-off boundary: no network client exists until Asaas is explicitly enabled. */
public final class DisabledAsaasPaymentGateway implements AsaasPaymentGateway {
    @Override
    public boolean available() {
        return false;
    }

    @Override
    public AsaasPixCharge createPixCharge(PixChargeRequest request) {
        throw new PaymentProviderUnavailableException("Asaas Pix integration is disabled");
    }

    @Override
    public AsaasHostedCheckout createCardCheckout(HostedCardCheckoutRequest request) {
        throw new PaymentProviderUnavailableException("Asaas card integration is disabled");
    }

    @Override
    public List<AsaasProviderPayment> findCheckoutPayments(String checkoutId) {
        throw new PaymentProviderUnavailableException("Asaas card integration is disabled");
    }

    @Override
    public void cancelCharge(String providerChargeId) {
        throw new PaymentProviderUnavailableException("Asaas Pix integration is disabled");
    }
}
