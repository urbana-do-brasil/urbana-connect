package br.com.urbana.connect.application.reception;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class TermsPropertiesTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void defaultsToNoApprovedDocuments() {
        contextRunner.run(context -> {
            TermsProperties properties = context.getBean(TermsProperties.class);
            assertThat(properties.approvedDocuments()).isEmpty();
            TermsDocumentPolicy policy = TermsDocumentPolicy.of(properties.approvedDocuments());
            assertThat(policy.isDefinitive("DECOR_PINTURA",
                    "https://fixtures.urbana.local/terms/decor-pintura", "v1")).isFalse();
        });
    }

    @Test
    void bindsExplicitApprovedDocumentPerService() {
        contextRunner.withPropertyValues(
                        "urbana.terms.approved[0].service-type=DECOR_PINTURA",
                        "urbana.terms.approved[0].resource=https://example.test/terms/decor-pintura-v2.pdf",
                        "urbana.terms.approved[0].version=2026-12-02")
                .run(context -> {
                    TermsProperties properties = context.getBean(TermsProperties.class);
                    TermsDocumentPolicy policy = TermsDocumentPolicy.of(properties.approvedDocuments());
                    assertThat(policy.isDefinitive("DECOR_PINTURA",
                            "https://example.test/terms/decor-pintura-v2.pdf", "2026-12-02")).isTrue();
                    assertThat(policy.isDefinitive("DECOR_INTERIORES",
                            "https://example.test/terms/decor-pintura-v2.pdf", "2026-12-02")).isFalse();
                    assertThat(policy.isDefinitive("DECOR_PINTURA",
                            "https://example.test/terms/decor-pintura-v2.pdf", "2026-12-01")).isFalse();
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TermsProperties.class)
    static class PropertiesConfiguration {
    }
}
