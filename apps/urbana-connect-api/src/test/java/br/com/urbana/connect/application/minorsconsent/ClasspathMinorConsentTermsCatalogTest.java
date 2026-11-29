package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClasspathMinorConsentTermsCatalogTest {

    @Test
    void servesTheUpdatedTermWithTheOfficialContactsAndThreeMonthRetention() {
        MinorConsentTermsCatalog catalog = new ClasspathMinorConsentTermsCatalog(
                "2026-11-29-mvp-draft", "consent/minor-consent-term.txt");

        MinorConsentTerms terms = catalog.current();

        assertThat(terms.version()).isEqualTo("2026-11-29-mvp-draft");
        assertThat(terms.text()).contains("três meses");
        assertThat(terms.text()).contains("juridico@urbanadobrasil.com");
        assertThat(terms.text()).contains("(83) 98213-9699");
        assertThat(terms.text()).contains("000.000.000-00");
        assertThat(terms.text()).contains("11 dígitos");
        assertThat(terms.text()).doesNotContain("[inserir").doesNotContain("1 mês");
        assertThat(terms.hash()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(terms.hash()).isEqualTo(MinorConsentTerms.sha256(terms.text()));
    }
}
