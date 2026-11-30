package br.com.urbana.connect.domain.payment.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class JointChargeTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void pendingCreationKeepsOneImmutableEvidenceSnapshotPerUnitAndDisclosesTheTotal() {
        JointCharge charge = JointCharge.pendingCreation("charge-1", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-sala", NOW.minusSeconds(10)),
                        draft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-quarto", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-sala", "unit-quarto", "hash-quarto"), "idem-1", NOW);

        assertThat(charge.expectedAmount()).isEqualByComparingTo("650.00");
        assertThat(charge.itemizedSummary())
                .contains("Decor Interiores", "sala", "R$ 400,00")
                .contains("Decor Pintura", "quarto", "R$ 250,00")
                .contains("Total: R$ 650,00");
        assertThat(charge.items()).hasSize(2);
        assertThat(charge.items().getFirst().termsPresentationId()).isEqualTo("terms-sala");
        assertThat(charge.items().getFirst().acceptanceTextExact()).isEqualTo("Aceito os termos");
        assertThat(charge.items().getFirst().briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(charge.current()).isFalse();
        assertThat(charge.status()).isEqualTo(JointChargeStatus.PENDING_CREATION);
    }

    @Test
    void rejectsTheSameContractingUnitTwiceInOneCharge() {
        assertThatIllegalArgumentException().isThrownBy(() -> JointCharge.pendingCreation(
                "charge-1", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-a", NOW.minusSeconds(10)),
                        draft("unit-sala", "sala", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-b", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-a"), "idem-1", NOW));
    }

    @Test
    void activationAndReleasePreserveOneReleaseStatePerUnit() {
        JointCharge charge = JointCharge.pendingCreation("charge-1", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-sala", NOW.minusSeconds(10)),
                        draft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-quarto", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-sala", "unit-quarto", "hash-quarto"), "idem-1", NOW)
                .activate(new AsaasPixCharge("pay_1", "PENDING",
                        "https://sandbox.asaas.com/i/pay_1", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));

        assertThat(charge.status()).isEqualTo(JointChargeStatus.RELEASED);
        assertThat(charge.released()).isTrue();
        assertThat(charge.releasedAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(charge.items()).allSatisfy(item -> {
            assertThat(item.status()).isEqualTo(JointChargeItemStatus.RELEASED);
            assertThat(item.releasedAt()).isEqualTo(NOW.plusSeconds(3));
        });
    }

    @Test
    void supersedingKeepsTheOldItemsForHistoryAndALatePaymentOnlyFlagsHumanReview() {
        JointCharge old = JointCharge.pendingCreation("charge-old", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-sala", NOW.minusSeconds(10)),
                        draft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-quarto", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-sala", "unit-quarto", "hash-quarto"), "idem-old", NOW)
                .activate(new AsaasPixCharge("pay_old", "PENDING",
                        "https://sandbox.asaas.com/i/pay_old", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2));

        JointCharge superseded = old.supersede("charge-new", NOW.plusSeconds(20));
        JointCharge paid = superseded.markPaidOnSuperseded(new BigDecimal("650.00"), "RECEIVED",
                NOW.plusSeconds(30));

        assertThat(superseded.current()).isFalse();
        assertThat(superseded.status()).isEqualTo(JointChargeStatus.SUPERSEDED);
        assertThat(superseded.supersededByChargeId()).isEqualTo("charge-new");
        assertThat(superseded.items()).allSatisfy(item ->
                assertThat(item.status()).isEqualTo(JointChargeItemStatus.SUPERSEDED));
        assertThat(paid.status()).isEqualTo(JointChargeStatus.PAID_ON_SUPERSEDED);
        assertThat(paid.requiresHumanReview()).isTrue();
        assertThat(paid.reviewReason()).isEqualTo("PAYMENT_ON_SUPERSEDED_CHARGE");
        assertThat(paid.paidAmount()).isEqualByComparingTo("650.00");
        assertThat(paid.paidAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(paid.items()).allSatisfy(item -> {
            assertThat(item.status()).isEqualTo(JointChargeItemStatus.SUPERSEDED);
            assertThat(item.requiresHumanReview()).isTrue();
        });
    }

    @Test
    void rotatingOneUnitLocatorLeavesTheOtherUnitEvidenceUntouched() {
        JointCharge released = JointCharge.pendingCreation("charge-1", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-sala", NOW.minusSeconds(10)),
                        draft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-quarto", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-sala", "unit-quarto", "hash-quarto"), "idem-1", NOW)
                .activate(new AsaasPixCharge("pay_1", "PENDING",
                        "https://sandbox.asaas.com/i/pay_1", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));

        JointCharge rotated = released.rotateBriefingToken("unit-sala", "hash-sala-new",
                NOW.plusSeconds(4));

        assertThat(rotated.itemByContractingUnitId("unit-sala").orElseThrow().briefingTokenHash())
                .isEqualTo("hash-sala-new");
        assertThat(rotated.itemByContractingUnitId("unit-quarto").orElseThrow().briefingTokenHash())
                .isEqualTo("hash-quarto");
        assertThat(rotated.itemByContractingUnitId("unit-quarto").orElseThrow().acceptanceTextExact())
                .isEqualTo("Aceito os termos");
        assertThat(released.itemByContractingUnitId("unit-sala").orElseThrow().briefingTokenHash())
                .isEqualTo("hash-sala");
    }

    @Test
    void aReleasedChargeCanNeverBeSuperseded() {
        JointCharge released = JointCharge.pendingCreation("charge-1", "contact-1", "conversation-1",
                List.of(
                        draft("unit-sala", "sala", "DECOR_INTERIORES", "Decor Interiores",
                                "400.00", "terms-sala", NOW.minusSeconds(10)),
                        draft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura",
                                "250.00", "terms-quarto", NOW.minusSeconds(9))),
                Map.of("unit-sala", "hash-sala", "unit-quarto", "hash-quarto"), "idem-1", NOW)
                .activate(new AsaasPixCharge("pay_1", "PENDING",
                        "https://sandbox.asaas.com/i/pay_1", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));

        assertThatIllegalStateException().isThrownBy(() ->
                released.supersede("charge-new", NOW.plusSeconds(4)));
    }

    private static JointChargeItemDraft draft(String unitId, String environment, String serviceType,
                                              String serviceName, String amount, String presentationId,
                                              Instant acceptedAt) {
        return new JointChargeItemDraft(unitId, "conversation-1", serviceType, serviceName, environment,
                "environment-message-" + unitId, presentationId,
                "https://fixtures.urbana.local/terms/" + serviceType.toLowerCase(),
                "v1", "acceptance-message-" + presentationId, "acceptance-event-" + presentationId,
                "Aceito os termos", acceptedAt, new BigDecimal(amount));
    }
}
