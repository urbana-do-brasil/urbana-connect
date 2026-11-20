package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;

/** Boundary for server-owned Asaas Pix charge creation. */
public interface AsaasPaymentGateway {
    boolean available();

    AsaasPixCharge createPixCharge(PixChargeRequest request);

    /**
     * Whether this adapter can remove a still-payable charge before a revised
     * summary replaces it. Asaas exposes {@code DELETE /v3/payments/{id}} for
     * that purpose; removal never refunds an amount already paid.
     */
    default boolean supportsCancellation() {
        return false;
    }

    /**
     * Removes a still-payable provider charge. A provider that cannot confirm
     * removal must throw; callers then keep the old charge blocked for human
     * regularization instead of assuming it was disabled.
     */
    default void cancelCharge(String providerChargeId) {
        throw new UnsupportedOperationException("payment cancellation is not supported by this adapter");
    }
}
