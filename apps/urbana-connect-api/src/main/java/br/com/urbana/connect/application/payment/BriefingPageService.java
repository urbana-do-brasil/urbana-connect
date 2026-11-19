package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

/** Resolves the opaque briefing locator without exposing any client content. */
public class BriefingPageService {
    private static final int MAX_TOKEN_LENGTH = 256;

    private final PaymentChargeGateway charges;

    public BriefingPageService(PaymentChargeGateway charges) {
        this.charges = Objects.requireNonNull(charges, "charges");
    }

    public BriefingView view(String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            return BriefingView.notFound();
        }
        Optional<PaymentCharge> found = charges.findByBriefingTokenHash(sha256(token));
        if (found.isEmpty()) {
            return BriefingView.notFound();
        }
        PaymentCharge charge = found.orElseThrow();
        if (charge.status() == PaymentChargeStatus.RELEASED) {
            return new BriefingView(true, true, false);
        }
        if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED
                || charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return new BriefingView(true, false, true);
        }
        return new BriefingView(true, false, false);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("unable to hash briefing token", exception);
        }
    }

    public record BriefingView(boolean found, boolean released, boolean reviewPending) {
        static BriefingView notFound() {
            return new BriefingView(false, false, false);
        }
    }
}
