package br.com.urbana.connect.domain.reception.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FacadeBudgetTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    @Test
    void quotesOneAndTwoUnitsFromTheApprovedCatalogPrice() {
        FacadeBudget.Quote one = FacadeBudget.Quote.of(1, new BigDecimal("350.00"));
        assertThat(one.units()).isEqualTo(1);
        assertThat(one.unitAmount()).isEqualByComparingTo("350.00");
        assertThat(one.total()).isEqualByComparingTo("350.00");
        assertThat(one.disclosure())
                .isEqualTo("Decor Fachada: 1 × R$ 350,00 = R$ 350,00");

        FacadeBudget.Quote two = FacadeBudget.quote(List.of(
                new FacadeBudget.Line("DECOR_FACHADA", "parede externa", new BigDecimal("350.00")),
                new FacadeBudget.Line("DECOR_FACHADA", "muro", new BigDecimal("350.00"))))
                .orElseThrow();
        assertThat(two.units()).isEqualTo(2);
        assertThat(two.unitAmount()).isEqualByComparingTo("350.00");
        assertThat(two.total()).isEqualByComparingTo("700.00");
        assertThat(two.disclosure())
                .isEqualTo("Decor Fachada: 2 × R$ 350,00 = R$ 700,00");
    }

    @Test
    void refusesAmbiguousOrInconsistentLinesInsteadOfInventingAQuote() {
        assertThat(FacadeBudget.quote(List.of(
                new FacadeBudget.Line("DECOR_FACHADA", "parede e muro", new BigDecimal("350.00")))))
                .isEmpty();
        assertThat(FacadeBudget.quote(List.of(
                new FacadeBudget.Line("DECOR_FACHADA", "fachada", new BigDecimal("350.00")),
                new FacadeBudget.Line("DECOR_FACHADA", "muro", new BigDecimal("400.00")))))
                .isEmpty();
        assertThat(FacadeBudget.quote(List.of(
                new FacadeBudget.Line("DECOR_PINTURA", "quarto", new BigDecimal("250.00")))))
                .isEmpty();
        assertThatThrownBy(() -> new FacadeBudget.Quote(2, new BigDecimal("350.00"),
                new BigDecimal("350.00")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("total");
        assertThatThrownBy(() -> FacadeBudget.Quote.of(0, new BigDecimal("350.00")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one unit");
    }

    @Test
    void recognizesOnlyExplicitSingleUnitsAsResolvedFacadeScope() {
        assertThat(FacadeBudget.applies("DECOR_FACHADA")).isTrue();
        assertThat(FacadeBudget.applies("decor_fachada")).isTrue();
        assertThat(FacadeBudget.applies("DECOR_PINTURA")).isFalse();

        for (String resolved : List.of("fachada", "muro", "parede externa",
                "fachada frontal", "fachada lateral 2", "muro de frente", "parede externa dos fundos 1")) {
            assertThat(FacadeBudget.unresolved("DECOR_FACHADA", resolved))
                    .as(resolved).isFalse();
        }
        for (String ambiguous : List.of("parede e muro", "fachada e muro", "parede",
                "2 fachadas", "fachada, muro", " ")) {
            assertThat(FacadeBudget.unresolved("DECOR_FACHADA", ambiguous))
                    .as(ambiguous).isTrue();
        }
        assertThat(FacadeBudget.unresolved("DECOR_FACHADA", null)).isTrue();
        assertThat(FacadeBudget.unresolved("DECOR_PINTURA", "parede e muro")).isFalse();
    }

    @Test
    void contractingOrderSummaryUsesTheIsolatedFacadeBudgetDisclosure() {
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_FACHADA", "Decor Fachada", "muro", "message-muro",
                        "unit-muro", new BigDecimal("350.00"), NOW)
                .addItem("item-2", "DECOR_FACHADA", "Decor Fachada", "parede externa",
                        "message-parede", "unit-parede", new BigDecimal("350.00"), NOW.plusSeconds(1));

        assertThat(order.summary())
                .isEqualTo("1. Decor Fachada — muro — R$ 350,00\n"
                        + "2. Decor Fachada — parede externa — R$ 350,00\n"
                        + "Decor Fachada: 2 × R$ 350,00 = R$ 700,00\n"
                        + "Total: R$ 700,00");
        assertThat(order.total()).isEqualByComparingTo("700.00");
    }
}
