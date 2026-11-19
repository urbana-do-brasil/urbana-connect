package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;

/** Boundary for server-owned Asaas Pix charge creation. */
public interface AsaasPaymentGateway {
    boolean available();

    AsaasPixCharge createPixCharge(PixChargeRequest request);
}
