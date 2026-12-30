package br.com.urbana.connect.application.reception;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TermsDocumentPolicyTest {
    private static final List<String> SERVICES = List.of(
            "DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA");

    @Test
    void everyEditorialMinutaPdfIsBlockedUntilExplicitlyApproved() {
        TermsDocumentPolicy policy = TermsDocumentPolicy.empty();
        for (String service : SERVICES) {
            String slug = service.substring("DECOR_".length()).toLowerCase();
            String resource = "http://localhost:3000/termos/" + slug + "-2026-12-01.pdf";
            assertThat(TermsDocumentPolicy.isLocalDocument(resource)).isTrue();
            assertThat(TermsDocumentPolicy.version(resource)).isEqualTo("2026-12-01");
            assertThat(TermsDocumentPolicy.isEditorialMinuta(resource)).isTrue();
            assertThat(policy.isDefinitive(service, resource, "2026-12-01")).isFalse();
            assertThatThrownBy(() -> policy.requireDefinitive(service, resource, "2026-12-01"))
                    .isInstanceOf(TermsApprovalPendingException.class)
                    .hasMessageContaining("minuta");
            assertThatThrownBy(() -> TermsDocumentPolicy.of(List.of(
                    new TermsDocumentPolicy.ApprovedDocument(service, resource, "2026-12-01"))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("minuta");
        }
        String futureLocalPdf = "http://localhost:3000/termos/decor-pintura-2027-01-15.pdf";
        assertThat(TermsDocumentPolicy.version(futureLocalPdf)).isEqualTo("2027-01-15");
        assertThat(TermsDocumentPolicy.isEditorialMinuta(futureLocalPdf)).isFalse();
        assertThat(policy.isDefinitive("DECOR_PINTURA", futureLocalPdf, "2027-01-15")).isFalse();
    }

    @Test
    void undatedLocalPdfDoesNotThrowAndIsBlockedByDefault() {
        String undated = "http://localhost:3000/termos/decor-sem-data.pdf";
        TermsDocumentPolicy policy = TermsDocumentPolicy.empty();

        assertThat(TermsDocumentPolicy.isLocalDocument(undated)).isTrue();
        assertThat(TermsDocumentPolicy.version(undated)).isNull();
        assertThatCode(() -> assertThat(TermsDocumentPolicy.isEditorialMinuta(undated)).isFalse())
                .doesNotThrowAnyException();
        assertThat(policy.isDefinitive("DECOR_INTERIORES", undated, "1")).isFalse();
        assertThatThrownBy(() -> policy.requireDefinitive("DECOR_INTERIORES", undated, "1"))
                .isInstanceOf(TermsApprovalPendingException.class)
                .hasMessageContaining("not explicitly approved");
        assertThatCode(() -> assertThat(TermsDocumentPolicy.isEditorialMinuta(null)).isFalse())
                .doesNotThrowAnyException();
        assertThat(policy.isDefinitive("DECOR_INTERIORES", null, "v1")).isFalse();
        assertThat(policy.isDefinitive("DECOR_INTERIORES", " ", "v1")).isFalse();
    }

    @Test
    void externalResourcesRequireExplicitServiceResourceAndVersion() {
        String fixture = "https://fixtures.urbana.local/terms/decor-pintura";
        String drive = "https://drive.google.com/file/d/example/view";
        TermsDocumentPolicy empty = TermsDocumentPolicy.empty();

        assertThat(empty.isDefinitive("DECOR_PINTURA", fixture, "v1")).isFalse();
        assertThat(empty.isDefinitive("DECOR_PINTURA", drive, "v1")).isFalse();
        assertThatThrownBy(() -> empty.requireDefinitive("DECOR_PINTURA", fixture, "v1"))
                .isInstanceOf(TermsApprovalPendingException.class)
                .hasMessageContaining("not explicitly approved");
        assertThat(empty.isDefinitive("DECOR_PINTURA", fixture, null)).isFalse();

        TermsDocumentPolicy approved = TermsDocumentPolicy.of(List.of(
                new TermsDocumentPolicy.ApprovedDocument("DECOR_PINTURA", fixture, "test-v1")));
        assertThat(approved.isDefinitive("DECOR_PINTURA", fixture, "test-v1")).isTrue();
        assertThat(approved.requireApprovedVersion("DECOR_PINTURA", fixture)).isEqualTo("test-v1");
        assertThat(approved.isDefinitive("DECOR", fixture, "test-v1")).isFalse();
        assertThat(approved.isDefinitive("DECOR_INTERIORES", fixture, "test-v1")).isFalse();
        assertThat(approved.isDefinitive("DECOR_PINTURA", drive, "test-v1")).isFalse();
        assertThat(approved.isDefinitive("DECOR_PINTURA", fixture, "test-v2")).isFalse();
        assertThat(approved.isDefinitive("DECOR_PINTURA", fixture, null)).isFalse();
        assertThat(approved.isDefinitive("DECOR_PINTURA", fixture, " ")).isFalse();
        assertThatThrownBy(() -> approved.requireDefinitive("DECOR_PINTURA", fixture, "test-v2"))
                .isInstanceOf(TermsApprovalPendingException.class)
                .hasMessageContaining("version");
    }

    @Test
    void explicitApprovalCanTargetAnUndatedPdfWithAnExplicitVersionAndRejectsInvalidConfiguration() {
        String undated = "http://localhost:3000/termos/decor-sem-data.pdf";
        TermsDocumentPolicy approved = TermsDocumentPolicy.of(List.of(
                new TermsDocumentPolicy.ApprovedDocument("DECOR_REFORMA", undated, "revisao-2")));
        assertThat(approved.isDefinitive("DECOR_REFORMA", undated, "revisao-2")).isTrue();
        assertThat(approved.requireApprovedVersion("DECOR_REFORMA", undated)).isEqualTo("revisao-2");

        String fixture = "https://fixtures.urbana.local/terms/decor-pintura";
        assertThatThrownBy(() -> TermsDocumentPolicy.of(List.of(
                new TermsDocumentPolicy.ApprovedDocument("DECOR_PINTURA", fixture, "v1"),
                new TermsDocumentPolicy.ApprovedDocument("DECOR_PINTURA", fixture, "v2"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate");
        assertThatThrownBy(() -> TermsDocumentPolicy.of(List.of(
                new TermsDocumentPolicy.ApprovedDocument("DECOR_PINTURA", fixture, " "))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("version");
        assertThatThrownBy(() -> TermsDocumentPolicy.of(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
