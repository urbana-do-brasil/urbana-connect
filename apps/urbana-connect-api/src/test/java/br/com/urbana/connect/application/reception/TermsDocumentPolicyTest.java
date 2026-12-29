package br.com.urbana.connect.application.reception;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TermsDocumentPolicyTest {
    @Test
    void everyEditorialMinutaPdfIsBlockedUntilExplicitlyApproved() {
        for (String slug : new String[]{"decor-interiores", "decor-pintura", "decor-fachada", "decor-reforma"}) {
            String resource = "http://localhost:3000/termos/" + slug + "-2026-12-01.pdf";
            assertThat(TermsDocumentPolicy.isLocalDocument(resource)).isTrue();
            assertThat(TermsDocumentPolicy.version(resource)).isEqualTo("2026-12-01");
            assertThat(TermsDocumentPolicy.isEditorialMinuta(resource)).isTrue();
            assertThat(TermsDocumentPolicy.isDefinitive(resource)).isFalse();
            assertThatThrownBy(() -> TermsDocumentPolicy.requireDefinitive(resource))
                    .isInstanceOf(TermsApprovalPendingException.class)
                    .hasMessageContaining("minuta");
        }
        String futureLocalPdf = "http://localhost:3000/termos/decor-pintura-2027-01-15.pdf";
        assertThat(TermsDocumentPolicy.version(futureLocalPdf)).isEqualTo("2027-01-15");
        assertThat(TermsDocumentPolicy.isEditorialMinuta(futureLocalPdf)).isFalse();
        assertThat(TermsDocumentPolicy.isDefinitive(futureLocalPdf)).isFalse();
    }

    @Test
    void legacyExternalResourcesKeepCurrentBehaviorAndVersionBindingIsExact() {
        String fixture = "https://fixtures.urbana.local/terms/decor-pintura";
        String drive = "https://drive.google.com/file/d/example/view";
        assertThat(TermsDocumentPolicy.isLocalDocument(fixture)).isFalse();
        assertThat(TermsDocumentPolicy.version(fixture)).isNull();
        assertThat(TermsDocumentPolicy.isDefinitive(fixture)).isTrue();
        assertThat(TermsDocumentPolicy.isDefinitive(drive)).isTrue();
        assertThat(TermsDocumentPolicy.matchesRecordedVersion(fixture, "v1")).isTrue();
        assertThat(TermsDocumentPolicy.matchesRecordedVersion(fixture, null)).isTrue();

        String minuta = "http://localhost:3000/termos/decor-pintura-2026-12-01.pdf";
        assertThat(TermsDocumentPolicy.matchesRecordedVersion(minuta, "2026-12-01")).isTrue();
        assertThat(TermsDocumentPolicy.matchesRecordedVersion(minuta, "2026-12-02")).isFalse();
        assertThatThrownBy(() -> TermsDocumentPolicy.requireRecordedVersion(minuta, "obsolete"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("version");
        assertThat(TermsDocumentPolicy.isDefinitive(null)).isFalse();
        assertThat(TermsDocumentPolicy.isDefinitive(" ")).isFalse();
    }
}
