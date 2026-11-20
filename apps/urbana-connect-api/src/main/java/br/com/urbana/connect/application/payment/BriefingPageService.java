package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves the opaque briefing locator without exposing any client content.
 * The public {@link #view(String)} signature remains the gate used by the T01
 * page; {@link #access(String)} adds the charge-to-unit context that the
 * protected briefing slice can consume without changing the page contract.
 */
public class BriefingPageService {
    private static final int MAX_TOKEN_LENGTH = 256;

    private final PaymentChargeGateway charges;
    private final JointChargeGateway jointCharges;

    public BriefingPageService(PaymentChargeGateway charges) {
        this(charges, null);
    }

    public BriefingPageService(PaymentChargeGateway charges, JointChargeGateway jointCharges) {
        this.charges = Objects.requireNonNull(charges, "charges");
        this.jointCharges = jointCharges;
    }

    public BriefingView view(String token) {
        BriefingAccess access = access(token);
        return new BriefingView(access.found(), access.released(), access.reviewPending());
    }

    public BriefingAccess access(String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            return BriefingAccess.notFound();
        }
        String tokenHash = sha256(token);

        Optional<PaymentCharge> single = charges.findByBriefingTokenHash(tokenHash);
        if (single.isPresent()) {
            PaymentCharge charge = single.orElseThrow();
            return new BriefingAccess(true, charge.released(),
                    charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED
                            || charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED,
                    "SINGLE_UNIT", charge.id(), charge.id(), charge.contractingUnitId(),
                    charge.serviceType(), null, charge.conversationId(), charge.contactId(),
                    charge.termsPresentationId(), charge.releasedAt());
        }

        if (jointCharges != null) {
            Optional<JointCharge> joint = jointCharges.findByBriefingTokenHash(tokenHash);
            if (joint.isPresent()) {
                JointCharge charge = joint.orElseThrow();
                JointChargeItem item = charge.itemByBriefingTokenHash(tokenHash).orElse(null);
                if (item != null) {
                    boolean reviewPending = charge.requiresHumanReview()
                            || item.requiresHumanReview();
                    return new BriefingAccess(true, item.released(), reviewPending, "JOINT_ITEM",
                            charge.id(), item.itemId(), item.contractingUnitId(), item.serviceType(),
                            item.environmentLabel(), item.conversationId(), charge.contactId(),
                            item.termsPresentationId(), item.releasedAt());
                }
            }
        }
        return BriefingAccess.notFound();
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

    /**
     * Release lookup for one briefing token. For a joint charge the scope is
     * {@code JOINT_ITEM} and the unit fields identify exactly which item the
     * token authorizes; single-unit charges keep their original fields.
     */
    public record BriefingAccess(
            boolean found,
            boolean released,
            boolean reviewPending,
            String scope,
            String chargeId,
            String itemId,
            String contractingUnitId,
            String serviceType,
            String environmentLabel,
            String conversationId,
            String contactId,
            String termsPresentationId,
            java.time.Instant releasedAt) {

        static BriefingAccess notFound() {
            return new BriefingAccess(false, false, false, null, null, null, null, null, null,
                    null, null, null, null);
        }
    }
}
