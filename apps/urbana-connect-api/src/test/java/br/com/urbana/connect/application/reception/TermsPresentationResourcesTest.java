package br.com.urbana.connect.application.reception;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TermsPresentationResourcesTest {
    @Test
    void facadeRequiresTheExactSummaryAndLinkInTheOutboundMessageEvenForMixedOrders() {
        String quote = "Total: R$ 700,00 link";
        var payload = Map.of("customerMessage", quote, "termsUrl", "link", "summary", "Total: R$ 700,00",
                "items", List.of(Map.of("serviceType", "DECOR_FACHADA")));
        assertThat(TermsPresentationResources.disclosed(payload, "DECOR_PINTURA", "link")).isFalse();
        assertThat(TermsPresentationResources.disclosed(payload, "DECOR_FACHADA", "Total: R$ 350,00 link")).isFalse();
        assertThat(TermsPresentationResources.disclosed(payload, "DECOR_FACHADA", "Total: R$ 700,00")).isFalse();
        assertThat(TermsPresentationResources.disclosed(payload, "DECOR_FACHADA", "Total: R$ 700,00 link")).isTrue();
        assertThat(TermsPresentationResources.withQuote(payload, "R$ 350,00 link")).isEqualTo(quote);
        assertThat(TermsPresentationResources.withQuote(payload, "Preciso de ajuda")).isEqualTo("Preciso de ajuda");
        var legacy = Map.of("url", "link");
        assertThat(TermsPresentationResources.disclosed(legacy, "DECOR_FACHADA", "link")).isFalse();
        assertThat(TermsPresentationResources.disclosed(legacy, "DECOR_PINTURA", "link")).isTrue();
    }
}
