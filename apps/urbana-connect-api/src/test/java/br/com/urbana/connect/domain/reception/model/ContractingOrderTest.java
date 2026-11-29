package br.com.urbana.connect.domain.reception.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractingOrderTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void disclosesANumberedSummaryWithPricesAndTotal() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", "unit-quarto", new BigDecimal("250.00"), NOW);

        assertThat(order.items()).hasSize(2);
        assertThat(order.total()).isEqualByComparingTo("650.00");
        assertThat(order.summary())
                .startsWith("1. Decor Interiores — sala — R$ 400,00")
                .contains("2. Decor Pintura — quarto — R$ 250,00")
                .endsWith("Total: R$ 650,00");
        assertThat(order.revision()).isEqualTo(2);
        assertThat(order.history()).extracting(ContractingOrderRevision::changeType)
                .containsExactly("ITEM_ADDED", "ITEM_ADDED");
        assertThat(order.nextAcceptanceNumber()).hasValue(1);
        assertThat(order.allAccepted()).isFalse();
    }

    @Test
    void everyCompositionChangeInvalidatesAllPreviousAcceptances() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", "unit-quarto", new BigDecimal("250.00"), NOW);
        Instant acceptedAt = NOW.plusSeconds(10);
        order = order.accept(1, "terms-sala", "https://terms/decor-interiores", acceptedAt,
                acceptedAt).accept(2, "terms-quarto", "https://terms/decor-pintura",
                acceptedAt, acceptedAt);
        assertThat(order.allAccepted()).isTrue();

        ContractingOrder changed = order.changeItem(2, "DECOR_PINTURA", "Decor Pintura",
                "varanda", "message-varanda", "unit-varanda", new BigDecimal("250.00"),
                NOW.plusSeconds(20));

        assertThat(changed.items()).allSatisfy(item -> {
            assertThat(item.accepted()).isFalse();
            assertThat(item.termsPresentationId()).isNull();
            assertThat(item.acceptanceRequiredSince()).isEqualTo(NOW.plusSeconds(20));
        });
        assertThat(changed.items().get(1).itemId()).isEqualTo("item-2");
        assertThat(changed.items().get(1).environmentLabel()).isEqualTo("varanda");
        assertThat(changed.summary()).contains("2. Decor Pintura — varanda — R$ 250,00");
        assertThat(changed.history().getLast().changeType()).isEqualTo("ITEM_CHANGED");
    }

    @Test
    void removingAnItemRenumbersTheRemainingListAndInvalidatesItsAcceptance() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", "unit-quarto", new BigDecimal("250.00"), NOW);
        order = order.accept(1, "terms-sala", "https://terms/decor-interiores",
                NOW.plusSeconds(10), NOW.plusSeconds(10));

        ContractingOrder removed = order.removeItem(1, NOW.plusSeconds(20));

        assertThat(removed.items()).singleElement().satisfies(item -> {
            assertThat(item.itemId()).isEqualTo("item-2");
            assertThat(item.accepted()).isFalse();
        });
        assertThat(removed.summary()).startsWith("1. Decor Pintura — quarto")
                .endsWith("Total: R$ 250,00");
        assertThat(removed.history().getLast().changeType()).isEqualTo("ITEM_REMOVED");
    }

    @Test
    void rejectsAcceptanceEvidenceOlderThanTheCurrentComposition() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .changeItem(1, "DECOR_INTERIORES", "Decor Interiores", "sala de estar",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW.plusSeconds(10));

        assertThatThrownBy(() -> order.accept(1, "terms-old", "https://terms/decor-interiores",
                NOW.plusSeconds(5), NOW.plusSeconds(11)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("older");
    }

    @Test
    void aPriceChangeInvalidatesEveryAcceptanceEvenForTheUnchangedUnit() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", "unit-quarto", new BigDecimal("250.00"), NOW)
                .accept(1, "terms-sala", "https://terms/decor-interiores",
                        NOW.plusSeconds(10), NOW.plusSeconds(10))
                .accept(2, "terms-quarto", "https://terms/decor-pintura",
                        NOW.plusSeconds(10), NOW.plusSeconds(10));

        ContractingOrder repriced = order.reprice(java.util.Map.of(
                "DECOR_INTERIORES", new BigDecimal("420.00"),
                "DECOR_PINTURA", new BigDecimal("250.00")), NOW.plusSeconds(20));

        assertThat(repriced.items()).allSatisfy(item -> assertThat(item.accepted()).isFalse());
        assertThat(repriced.items().get(0).amount()).isEqualByComparingTo("420.00");
        assertThat(repriced.items().get(1).amount()).isEqualByComparingTo("250.00");
        assertThat(repriced.total()).isEqualByComparingTo("670.00");
        assertThat(repriced.history().getLast().changeType()).isEqualTo("PRICE_REFRESHED");
    }

    @Test
    void rejectsDuplicatedEnvironmentAndUnknownItemNumbers() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW);

        assertThatThrownBy(() -> order.addItem("item-2", "DECOR_PINTURA", "Decor Pintura",
                "sala", "message-sala", "unit-sala", new BigDecimal("250.00"), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already");
        assertThatThrownBy(() -> order.removeItem(2, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not present");
    }
}
