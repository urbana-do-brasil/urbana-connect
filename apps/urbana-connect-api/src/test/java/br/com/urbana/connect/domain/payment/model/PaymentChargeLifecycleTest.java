package br.com.urbana.connect.domain.payment.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Server-owned charge lifecycle; every invalid transition must fail closed. */
class PaymentChargeLifecycleTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String TOKEN_HASH = "hash-token";

    @Test
    void pendingCreationStartsAwaitingTheProvider() {
        PaymentCharge charge = charge();

        assertThat(charge.status()).isEqualTo(PaymentChargeStatus.PENDING_CREATION);
        assertThat(charge.providerChargeId()).isNull();
        assertThat(charge.current()).isTrue();
    }

    @Test
    void activationBindsTheProviderChargeExactlyOnce() {
        PaymentCharge active = charge().activate(pix(), NOW);

        assertThat(active.status()).isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
        assertThat(active.providerChargeId()).isEqualTo("pay-1");
        assertThat(active.awaitingPayment()).isTrue();

        assertThatThrownBy(() -> active.activate(pix(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a pending charge can be activated");
    }

    @Test
    void creationFailureIsTerminalAndOnlyAppliesToAPendingCharge() {
        PaymentCharge failed = charge().failCreation("provider rejected", NOW);

        assertThat(failed.status()).isEqualTo(PaymentChargeStatus.CREATION_FAILED);
        assertThat(failed.reviewReason()).isEqualTo("provider rejected");
        assertThat(failed.failCreation("again", NOW)).isSameAs(failed);
    }

    @Test
    void supersedeKeepsThePreviousChargeForAudit() {
        PaymentCharge superseded = charge().supersede("charge-2", NOW);

        assertThat(superseded.status()).isEqualTo(PaymentChargeStatus.SUPERSEDED);
        assertThat(superseded.current()).isFalse();
        assertThat(superseded.supersededByChargeId()).isEqualTo("charge-2");
    }

    @Test
    void aReleasedChargeCannotBeSuperseded() {
        PaymentCharge released = charge().activate(pix(), NOW).release("CONFIRMED", NOW);

        assertThatThrownBy(() -> released.supersede("charge-2", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a released charge cannot be superseded");
    }

    @Test
    void aLatePaymentOnASupersededChargeRequiresReview() {
        PaymentCharge paid = charge().supersede("charge-2", NOW)
                .markPaidOnSuperseded("CONFIRMED", NOW);

        assertThat(paid.status()).isEqualTo(PaymentChargeStatus.PAID_ON_SUPERSEDED);
        assertThat(paid.requiresHumanReview()).isTrue();
        assertThat(paid.reviewReason()).isEqualTo("PAYMENT_ON_SUPERSEDED_CHARGE");
    }

    @Test
    void onlyASupersededChargeCanRecordALatePayment() {
        assertThatThrownBy(() -> charge().markPaidOnSuperseded("CONFIRMED", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a superseded charge can record a late payment");
    }

    @Test
    void markReviewOnAReleasedChargeIsANoOp() {
        PaymentCharge released = charge().activate(pix(), NOW).release("CONFIRMED", NOW);

        assertThat(released.markReview("late", "CONFIRMED", NOW)).isSameAs(released);
    }

    @Test
    void abandonLeavesTheChargeUnpaidAndNonCurrent() {
        PaymentCharge abandoned = charge().abandon("replacement failed", NOW);

        assertThat(abandoned.status()).isEqualTo(PaymentChargeStatus.CREATION_FAILED);
        assertThat(abandoned.current()).isFalse();
        assertThat(abandoned.requiresHumanReview()).isTrue();
    }

    @Test
    void aReleasedChargeCannotBeAbandoned() {
        PaymentCharge released = charge().activate(pix(), NOW).release("CONFIRMED", NOW);

        assertThatThrownBy(() -> released.abandon("replacement failed", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a released charge cannot be abandoned");
    }

    @Test
    void providerStatusIsOnlyRecordedForAnAwaitingCharge() {
        PaymentCharge pending = charge();

        assertThat(pending.recordProviderStatus("RECEIVED", NOW)).isSameAs(pending);
        assertThat(pending.activate(pix(), NOW).recordProviderStatus("RECEIVED", NOW).providerStatus())
                .isEqualTo("RECEIVED");
    }

    @Test
    void onlyTheCurrentAwaitingChargeCanBeReleased() {
        PaymentCharge released = charge().activate(pix(), NOW).release("CONFIRMED", NOW);

        assertThat(released.status()).isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(released.releasedAt()).isEqualTo(NOW);

        PaymentCharge replacement = charge("charge-2", false);
        assertThatThrownBy(() -> replacement.activate(pix(), NOW).release("CONFIRMED", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only the current awaiting charge can be released");
    }

    @Test
    void onlyAReleasedChargeCanRotateItsBriefingLocator() {
        PaymentCharge released = charge().activate(pix(), NOW).release("CONFIRMED", NOW);

        assertThat(released.rotateBriefingToken("new-hash", NOW).briefingTokenHash())
                .isEqualTo("new-hash");
        assertThatThrownBy(() -> charge().rotateBriefingToken("new-hash", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a released charge can rotate its briefing locator");
    }

    @Test
    void onlyAnAwaitingReplacementCanBecomeCurrent() {
        PaymentCharge replacement = charge("charge-2", false).activate(pix(), NOW);

        assertThat(replacement.makeCurrent(NOW).current()).isTrue();
        assertThatThrownBy(() -> replacement.makeCurrent(NOW).makeCurrent(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only an awaiting replacement charge can become current");
    }

    @Test
    void rejectsANonPositiveAmount() {
        assertThatThrownBy(() -> charge("charge-1", BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("expectedAmount must be positive");
    }

    @Test
    void aReleasedChargeMustCarryTheReleaseTime() {
        assertThatThrownBy(() -> new PaymentCharge("charge-1", "ASAAS", "pay-1", "conversation-1",
                "contact-1", "unit-1", "DECOR_INTERIORES", "terms-1", "terms", BigDecimal.TEN,
                "PIX", PaymentChargeStatus.RELEASED, true, "external", "idem", null, null, null, null,
                "CONFIRMED", TOKEN_HASH, false, null, null, NOW, NOW, null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("released charge must carry releasedAt");
    }

    @Test
    void comparesTheAcceptedAmountByNumericValue() {
        PaymentCharge charge = charge();

        assertThat(charge.matchesAcceptedAmount(new BigDecimal("10.00"))).isTrue();
        assertThat(charge.matchesAcceptedAmount(new BigDecimal("10.01"))).isFalse();
        assertThat(charge.matchesAcceptedAmount(null)).isFalse();
    }

    private static PaymentCharge charge() {
        return charge("charge-1");
    }

    private static PaymentCharge charge(String id) {
        return charge(id, BigDecimal.TEN);
    }

    private static PaymentCharge charge(String id, BigDecimal amount) {
        return PaymentCharge.pendingCreation(id, "conversation-1", "contact-1", "unit-1",
                "DECOR_INTERIORES", "terms-1", "terms", amount, TOKEN_HASH, "idem-" + id, NOW);
    }

    private static PaymentCharge charge(String id, boolean current) {
        return PaymentCharge.pendingCreation(id, "conversation-1", "contact-1", "unit-1",
                "DECOR_INTERIORES", "terms-1", "terms", BigDecimal.TEN, TOKEN_HASH, "idem-" + id,
                current, NOW);
    }

    private static AsaasPixCharge pix() {
        return new AsaasPixCharge("pay-1", "PENDING", "https://example.test/invoice", "payload",
                "image", NOW.plusSeconds(3600));
    }
}
