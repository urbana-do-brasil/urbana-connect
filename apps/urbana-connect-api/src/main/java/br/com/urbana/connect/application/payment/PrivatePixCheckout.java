package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Supplier;

/** Private browser entry point into the same order payment flow used by the chat. */
public final class PrivatePixCheckout {
    private final FiscalFormService forms;
    private final Supplier<OpenOrderService> orders;
    private final ExclusiveOperation operations;
    private final PaymentChargeGateway charges;
    private final JointChargeGateway jointCharges;
    private final Clock clock;

    public PrivatePixCheckout(FiscalFormService forms, Supplier<OpenOrderService> orders,
                              ExclusiveOperation operations, PaymentChargeGateway charges,
                              JointChargeGateway jointCharges, Clock clock) {
        this.forms = forms;
        this.orders = orders;
        this.operations = operations;
        this.charges = charges;
        this.jointCharges = jointCharges;
        this.clock = clock;
    }

    public FiscalFormService.Receipt submit(String token, String code, FiscalDataInput input) {
        FiscalFormRequest request = forms.verify(token, code);
        if (request.orderRevision() == null) {
            return forms.submit(token, code, input);
        }
        return operations.run(ExclusiveOperation.paymentKey(request.contactId()), () -> {
            requireCurrentOrder(request);
            return forms.submit(token, code, input);
        });
    }

    public PixDetails pix(String token, String code) {
        FiscalFormRequest request = forms.verify(token, code);
        if (request.orderRevision() == null || !request.used()) {
            throw new IllegalStateException("fiscal data must be submitted before requesting Pix");
        }
        return operations.run(ExclusiveOperation.paymentKey(request.contactId()), () -> {
            OpenOrderService order = requireCurrentOrder(request);
            OrderPaymentResult result = order.preparePayment(request.contactId(), "PIX", clock.instant()).payment();
            if (result == null || !"AWAITING_PAYMENT".equals(result.status()) || result.requiresHumanReview()) {
                throw new IllegalStateException("Pix is unavailable for this order");
            }
            String image = charges.findById(result.chargeId()).map(charge -> charge.pixEncodedImage())
                    .or(() -> jointCharges.findById(result.chargeId()).map(charge -> charge.pixEncodedImage()))
                    .orElse(null);
            return new PixDetails(result.amount(), result.pixPayload(), image, result.pixExpiresAt(),
                    result.invoiceUrl());
        });
    }

    private OpenOrderService requireCurrentOrder(FiscalFormRequest request) {
        OpenOrderService order = orders.get();
        if (order == null) {
            throw new IllegalStateException("order checkout is unavailable");
        }
        OpenOrderService.OrderView current = order.get(request.contactId());
        if (current.revision() != request.orderRevision() || !current.allAccepted()) {
            throw new IllegalStateException("order changed after the checkout link was issued");
        }
        return order;
    }

    public record PixDetails(BigDecimal amount, String copyPaste, String qrCodeBase64, Instant expiresAt,
                             String invoiceUrl) {}
}
