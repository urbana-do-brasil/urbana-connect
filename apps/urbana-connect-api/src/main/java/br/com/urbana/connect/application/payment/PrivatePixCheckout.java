package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.model.AsaasPixDetails;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/** Private browser entry point into the same order payment flow used by the chat. */
public final class PrivatePixCheckout {
    private final FiscalFormService forms;
    private final Supplier<OpenOrderService> orders;
    private final ExclusiveOperation operations;
    private final PaymentChargeGateway charges;
    private final JointChargeGateway jointCharges;
    private final AsaasPaymentGateway asaas;
    private final Clock clock;

    public PrivatePixCheckout(FiscalFormService forms, Supplier<OpenOrderService> orders,
                              ExclusiveOperation operations, PaymentChargeGateway charges,
                              JointChargeGateway jointCharges, AsaasPaymentGateway asaas, Clock clock) {
        this.forms = forms;
        this.orders = orders;
        this.operations = operations;
        this.charges = charges;
        this.jointCharges = jointCharges;
        this.asaas = asaas;
        this.clock = clock;
    }

    public FiscalFormService.Receipt submit(String token, String code, FiscalDataInput input) {
        FiscalFormRequest request = forms.verify(token, code);
        if (!request.hasOrderScope()) {
            return forms.submit(token, code, input);
        }
        requireCompleteOrderLink(request);
        if (request.used()) {
            throw new IllegalStateException("fiscal form link already used");
        }
        return operations.run(ExclusiveOperation.paymentKey(request.contactId()), () -> {
            orderService().prepareFiscalCheckout(request.contactId(), request.conversationId(),
                    request.orderId(), request.orderRevision(), clock.instant());
            return forms.submit(token, code, input);
        });
    }

    public PixDetails pix(String token, String code) {
        FiscalFormRequest request = forms.verify(token, code);
        if (request.paymentMethod() == PaymentMethod.CREDIT_CARD) {
            throw new IllegalStateException("card link cannot request Pix");
        }
        if (!request.hasOrderScope() || !request.used()) {
            throw new IllegalStateException("fiscal data must be submitted before requesting Pix");
        }
        requireCompleteOrderLink(request);
        return operations.run(ExclusiveOperation.paymentKey(request.contactId()), () -> {
            OpenOrderService order = orderService();
            var current = requireCurrentOrder(order, request);
            Instant now = clock.instant();
            OrderPaymentResult result = order.preparePayment(request.contactId(), "PIX", now).payment();
            if (result == null || !"AWAITING_PAYMENT".equals(result.status()) || result.requiresHumanReview()) {
                throw new IllegalStateException("Pix is unavailable for this order");
            }
            if (result.amount() == null || current.total().compareTo(result.amount()) != 0) {
                throw new IllegalStateException("Pix amount differs from order");
            }
            String image = charges.findById(result.chargeId()).map(charge -> charge.pixEncodedImage())
                    .or(() -> jointCharges.findById(result.chargeId()).map(charge -> charge.pixEncodedImage()))
                    .orElse(null);
            AsaasPixDetails details = new AsaasPixDetails(result.pixPayload(), image, result.pixExpiresAt());
            if (!details.usableAt(now) && result.providerChargeId() != null) {
                details = asaas.findPixDetails(result.providerChargeId());
            }
            if (!details.usableAt(now)) {
                details = AsaasPixDetails.EMPTY;
            }
            return new PixDetails(result.amount(), details.payload(), details.encodedImage(), details.expiresAt(),
                    result.invoiceUrl());
        });
    }

    private static void requireCompleteOrderLink(FiscalFormRequest request) {
        if (request.orderId() == null || request.orderId().isBlank() || request.orderRevision() == null) {
            throw new IllegalStateException("fiscal form link is ambiguous");
        }
    }

    public Summary summary(String token, String code) {
        FiscalFormRequest request = forms.verify(token, code);
        requireCompleteOrderLink(request);
        OpenOrderService.OrderView current = requireCurrentOrder(orderService(), request);
        List<Line> items = current.items().stream()
                .map(item -> new Line(item.serviceName(), item.environmentLabel(), item.amount()))
                .toList();
        return new Summary(items, current.total(), request.paymentMethod());
    }

    public record Line(String service, String environment, BigDecimal amount) {}
    public record Summary(List<Line> items, BigDecimal total, PaymentMethod paymentMethod) {}

    private static OpenOrderService.OrderView requireCurrentOrder(OpenOrderService order, FiscalFormRequest request) {
        OpenOrderService.OrderView current = order.get(request.contactId());
        if (current.orderId() == null
                || !current.orderId().equals(request.orderId())
                || current.revision() != request.orderRevision()
                || !current.allAccepted()) {
            throw new IllegalStateException("order changed after the checkout link was issued");
        }
        return current;
    }

    private OpenOrderService orderService() {
        OpenOrderService order = orders.get();
        if (order == null) {
            throw new IllegalStateException("order checkout is unavailable");
        }
        return order;
    }

    public record PixDetails(BigDecimal amount, String copyPaste, String qrCodeBase64, Instant expiresAt,
                             String invoiceUrl) {}
}
