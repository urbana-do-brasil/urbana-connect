package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasPixDetails;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;

import java.util.List;

/** Boundary for server-owned Asaas Pix charges and hosted single-payment card checkouts. */
public interface AsaasPaymentGateway {
    boolean available();

    default List<String> matchingCustomerIds(String taxId) {
        return List.of();
    }

    AsaasPixCharge createPixCharge(PixChargeRequest request);

    default AsaasPixDetails findPixDetails(String providerChargeId) {
        return AsaasPixDetails.EMPTY;
    }

    /**
     * Returns the provider customer for the validated fiscal identity, creating
     * it only when no customer with the same CPF/CNPJ exists. The application
     * never asks the payer to type fiscal data again on the provider page.
     */
    default AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
        throw new PaymentProviderUnavailableException(
                "Asaas customer registration is not supported by this adapter");
    }

    /**
     * Reconciles an automatically bound customer after the document lookup.
     * The lookup must resolve the tax id to exactly the bound customer before
     * any phone update. Empty, ambiguous, inconsistent or different-customer
     * results require review and must not create or update another customer.
     */
    default AsaasCustomer reconcileBoundCustomer(String customerId, AsaasCustomerRequest request) {
        throw new PaymentProviderUnavailableException(
                "Asaas bound customer reconciliation is not supported by this adapter");
    }

    /**
     * Updates the phone of an already-bound provider customer without repeating
     * the document lookup. Used only when finance explicitly chose the customer
     * and duplicate registrations must not reopen that decision.
     */
    default void reconcileCustomerPhone(String customerId, String phone) {
        // Adapters without a direct customer update keep the bound customer unchanged.
    }

    /**
     * Creates the provider-hosted single-payment credit-card checkout. The
     * application never receives or forwards card number, CVV or holder data.
     */
    default AsaasHostedCheckout createCardCheckout(HostedCardCheckoutRequest request) {
        throw new PaymentProviderUnavailableException(
                "Asaas hosted credit-card checkout is not supported by this adapter");
    }

    /**
     * Reads the payment linked to a checkout for provider-authoritative
     * status, amount, reference and payment-method verification.
     */
    default List<AsaasProviderPayment> findCheckoutPayments(String checkoutId) {
        throw new PaymentProviderUnavailableException(
                "Asaas checkout payment lookup is not supported by this adapter");
    }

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

    default void cancelCheckout(String checkoutId) {
        throw new UnsupportedOperationException("checkout cancellation is not supported by this adapter");
    }
}
