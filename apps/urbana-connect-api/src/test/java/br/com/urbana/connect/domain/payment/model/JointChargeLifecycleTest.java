package br.com.urbana.connect.domain.payment.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Multi-unit charge lifecycle and its fail-closed transitions. */
class JointChargeLifecycleTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void pendingCreationSumsTheDisclosedUnits() {
        JointCharge charge = charge();

        assertThat(charge.status()).isEqualTo(JointChargeStatus.PENDING_CREATION);
        assertThat(charge.expectedAmount()).isEqualByComparingTo("30");
        assertThat(charge.items()).hasSize(2);
        assertThat(charge.current()).isFalse();
    }

    @Test
    void aJointChargeNeedsAtLeastOneUnit() {
        assertThatThrownBy(() -> JointCharge.pendingCreation("joint-1", "contact-1", "conversation-1",
                List.of(), Map.of(), "idem", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a joint charge must contain at least one unit");
    }

    @Test
    void aUnitCanAppearOnlyOnce() {
        List<JointChargeItemDraft> duplicated = List.of(draft("unit-1", "10"), draft("unit-1", "20"));

        assertThatThrownBy(() -> JointCharge.pendingCreation("joint-1", "contact-1", "conversation-1",
                duplicated, Map.of("unit-1", "hash"), "idem", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a contracting unit can appear only once in a joint charge");
    }

    @Test
    void activationBindsTheProviderChargeExactlyOnce() {
        JointCharge active = charge().activate(pix(), NOW);

        assertThat(active.status()).isEqualTo(JointChargeStatus.AWAITING_PAYMENT);
        assertThat(active.providerChargeId()).isEqualTo("pay-1");
        assertThat(active.items()).allMatch(item -> item.status() == JointChargeItemStatus.AWAITING_PAYMENT);

        assertThatThrownBy(() -> active.activate(pix(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a pending joint charge can be activated");
    }

    @Test
    void aHostedCheckoutActivationCarriesTheCheckoutUrl() {
        JointCharge active = charge().activate(
                new AsaasHostedCheckout("checkout-1", "ACTIVE", "https://example.test/checkout", "joint-1"),
                NOW);

        assertThat(active.invoiceUrl()).isEqualTo("https://example.test/checkout");
        assertThat(active.pixPayload()).isNull();
    }

    @Test
    void onlyANonCurrentAwaitingReplacementCanBecomeCurrent() {
        JointCharge active = active();

        assertThatThrownBy(() -> active.makeCurrent(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only an awaiting replacement charge can become current");
    }

    @Test
    void creationFailureMarksTheChargeAndEveryUnitForReview() {
        JointCharge failed = charge().failCreation("provider rejected", NOW);

        assertThat(failed.status()).isEqualTo(JointChargeStatus.CREATION_FAILED);
        assertThat(failed.requiresHumanReview()).isTrue();
        assertThat(failed.items()).allMatch(JointChargeItem::requiresHumanReview);

        JointCharge active = charge().activate(pix(), NOW);
        assertThat(active.failCreation("again", NOW)).isSameAs(active);
    }

    @Test
    void abandonClosesAPendingOrAwaitingCharge() {
        JointCharge abandoned = charge().activate(pix(), NOW).abandon("replacement failed", NOW);

        assertThat(abandoned.status()).isEqualTo(JointChargeStatus.CREATION_FAILED);
        assertThat(abandoned.current()).isFalse();
        assertThat(abandoned.reviewReason()).isEqualTo("replacement failed");
    }

    @Test
    void aReleasedChargeCannotBeSuperseded() {
        JointCharge released = active().release(NOW);

        assertThatThrownBy(() -> released.supersede("joint-2", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a released charge cannot be superseded");
    }

    @Test
    void blockForReviewOnAReleasedChargeIsANoOp() {
        JointCharge released = active().release(NOW);

        assertThat(released.blockForReview("late", NOW)).isSameAs(released);
    }

    @Test
    void markReviewKeepsTheProviderStatus() {
        JointCharge reviewed = charge().activate(pix(), NOW)
                .markReview("ambiguous", "CONFIRMED", NOW);

        assertThat(reviewed.status()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED);
        assertThat(reviewed.providerStatus()).isEqualTo("CONFIRMED");
        assertThat(reviewed.reviewReason()).isEqualTo("ambiguous");
    }

    @Test
    void aCaptureOnAReviewRequiredChargePreservesTheReview() {
        JointCharge paid = charge().activate(pix(), NOW)
                .markReview("ambiguous", "CONFIRMED", NOW)
                .recordPaymentUnderReview(new BigDecimal("30.00"), "RECEIVED", NOW);

        assertThat(paid.status()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED);
        assertThat(paid.reviewReason()).isEqualTo("ambiguous");
        assertThat(paid.paidAmount()).isEqualByComparingTo("30");
        assertThat(paid.paidAt()).isEqualTo(NOW);
        assertThat(paid.providerStatus()).isEqualTo("RECEIVED");
    }

    @Test
    void aLatePaymentRequiresAPositiveAmount() {
        JointCharge superseded = charge().supersede("joint-2", NOW);

        assertThatThrownBy(() -> superseded.markPaidOnSuperseded(BigDecimal.ZERO, "CONFIRMED", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("paidAmount must be positive");
        assertThatThrownBy(() -> charge().markPaidOnSuperseded(BigDecimal.TEN, "CONFIRMED", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a superseded charge can record a late payment");
    }

    @Test
    void providerStatusIsOnlyRecordedWhileAwaitingPayment() {
        JointCharge pending = charge();

        assertThat(pending.recordProviderStatus("RECEIVED", NOW)).isSameAs(pending);
        assertThat(pending.activate(pix(), NOW).recordProviderStatus("RECEIVED", NOW).providerStatus())
                .isEqualTo("RECEIVED");
    }

    @Test
    void onlyTheCurrentAwaitingChargeCanBeReleased() {
        JointCharge released = active().release(NOW);

        assertThat(released.status()).isEqualTo(JointChargeStatus.RELEASED);
        assertThat(released.releasedAt()).isEqualTo(NOW);
        assertThat(released.items()).allMatch(item -> item.status() == JointChargeItemStatus.RELEASED);

        JointCharge replacement = charge("joint-2").activate(pix(), NOW);
        assertThatThrownBy(() -> replacement.release(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only the current awaiting charge can be released");
    }

    @Test
    void itemsCanBeFoundByUnitAndByLocatorHash() {
        JointCharge charge = charge();

        assertThat(charge.itemByContractingUnitId("unit-2")).isPresent();
        assertThat(charge.itemByContractingUnitId(" ")).isEmpty();
        assertThat(charge.itemByBriefingTokenHash("hash-unit-1")).isPresent();
        assertThat(charge.itemByBriefingTokenHash(null)).isEmpty();
    }

    private static JointCharge charge() {
        return charge("joint-1");
    }

    private static JointCharge charge(String id) {
        return JointCharge.pendingCreation(id, "contact-1", "conversation-1",
                List.of(draft("unit-1", "10"), draft("unit-2", "20")),
                Map.of("unit-1", "hash-unit-1", "unit-2", "hash-unit-2"), "idem-" + id, NOW);
    }

    private static JointCharge active() {
        return charge().activate(pix(), NOW).makeCurrent(NOW);
    }

    private static JointChargeItemDraft draft(String unitId, String amount) {
        return new JointChargeItemDraft(unitId, "conversation-1", "DECOR_INTERIORES", "Decor",
                "Sala", "message-1", "terms-1", "terms", "v1", "acceptance-1", "event-1",
                "texto aceito", NOW, new BigDecimal(amount));
    }

    private static AsaasPixCharge pix() {
        return new AsaasPixCharge("pay-1", "PENDING", "https://example.test/invoice", "payload",
                "image", NOW.plusSeconds(3600));
    }
}
