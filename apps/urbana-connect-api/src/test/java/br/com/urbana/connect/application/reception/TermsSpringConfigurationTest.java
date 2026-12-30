package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.servicecatalog.model.ServiceCatalogItem;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataContractingOrderRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHandoffConfirmationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionConversationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataTermsConsentAuditRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class TermsSpringConfigurationTest {
    private static final Instant NOW = Instant.parse("2027-02-01T12:00:00Z");
    private static final List<String> SERVICES = List.of(
            "DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA");
    private static final String FUTURE_VERSION = "2027-01-15";
    private static final String LOCAL_BASE = "http://localhost:3000";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ReceptionCoreConfiguration.class)
            .withBean(SpringDataReceptionConversationRepository.class,
                    () -> mock(SpringDataReceptionConversationRepository.class))
            .withBean(SpringDataTermsConsentAuditRepository.class,
                    () -> mock(SpringDataTermsConsentAuditRepository.class))
            .withBean(SpringDataContractingOrderRepository.class,
                    () -> mock(SpringDataContractingOrderRepository.class))
            .withBean(SpringDataHandoffConfirmationRepository.class,
                    () -> mock(SpringDataHandoffConfirmationRepository.class))
            .withBean(MongoTemplate.class, () -> mock(MongoTemplate.class));

    @Test
    void localBasePresentsExplicitFutureApprovedDocumentForAllFourServices() {
        List<String> properties = new ArrayList<>();
        properties.add("spring.profiles.active=poc");
        properties.add("urbana.poc.terms-base-url=" + LOCAL_BASE + "/");
        for (int index = 0; index < SERVICES.size(); index++) {
            String service = SERVICES.get(index);
            properties.addAll(approvalProperties(index, service, localResource(service), FUTURE_VERSION));
        }

        contextRunner.withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertThat(context).hasNotFailed();
            CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
            TermsAcceptanceUseCase acceptance = context.getBean(TermsAcceptanceUseCase.class);
            Map<String, ServiceCatalogItem> canonical = canonicalCatalog();

            for (String service : SERVICES) {
                String expected = localResource(service);
                assertThat(policy.termsUrl(service))
                        .isEqualTo(expected)
                        .doesNotContain("2026-12-01");
                assertThat(TermsDocumentPolicy.isEditorialMinuta(expected)).isFalse();
                assertThat(policy.isCurrentTerms(service, expected, FUTURE_VERSION)).isTrue();
                assertThat(policy.isCurrentTerms(service, expected, "2026-12-01")).isFalse();
                assertThat(acceptance.requireApprovedVersion(service, expected)).isEqualTo(FUTURE_VERSION);
                assertServiceCoherence(policy, canonical.get(service));

                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("contact-" + service, NOW), service, NOW);
                ReceptionConversation presented = policy.presentTerms(selected, List.of(), NOW);
                assertThat(presented.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
                ReceptionConversation accepted = policy.acceptTerms(
                        presented, "aceito os termos", NOW.plusSeconds(1));
                assertThat(accepted.termsStatus()).isEqualTo(TermsStatus.ACCEPTED);
                assertThat(policy.termsUrl(service)).isEqualTo(expected);
            }
        });
    }

    @Test
    void externalCatalogPresentsExplicitApprovedDocumentMatchingCatalogForAllFourServices() {
        List<String> properties = new ArrayList<>();
        Map<String, ServiceCatalogItem> canonical = canonicalCatalog();
        for (int index = 0; index < SERVICES.size(); index++) {
            String service = SERVICES.get(index);
            properties.addAll(approvalProperties(index, service,
                    canonical.get(service).termsResource(), FUTURE_VERSION));
        }

        contextRunner.withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertThat(context).hasNotFailed();
            CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
            TermsAcceptanceUseCase acceptance = context.getBean(TermsAcceptanceUseCase.class);

            for (String service : SERVICES) {
                String expected = canonical.get(service).termsResource();
                assertThat(policy.termsUrl(service)).isEqualTo(expected);
                assertThat(policy.isCurrentTerms(service, expected, FUTURE_VERSION)).isTrue();
                assertThat(policy.isCurrentTerms(service, expected, "v1")).isFalse();
                assertThat(acceptance.requireApprovedVersion(service, expected)).isEqualTo(FUTURE_VERSION);
                assertServiceCoherence(policy, canonical.get(service));

                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("external-" + service, NOW), service, NOW);
                ReceptionConversation presented = policy.presentTerms(selected, List.of(), NOW);
                ReceptionConversation accepted = policy.acceptTerms(
                        presented, "aceito os termos", NOW.plusSeconds(1));
                assertThat(accepted.termsStatus()).isEqualTo(TermsStatus.ACCEPTED);
            }
        });
    }

    @Test
    void emptyConfigurationBlocksAllFourServicesWithLocalBaseAndWithExternalCatalog() {
        contextRunner.withPropertyValues(
                        "spring.profiles.active=poc",
                        "urbana.poc.terms-base-url=" + LOCAL_BASE)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
                    for (String service : SERVICES) {
                        String draft = LOCAL_BASE + "/termos/decor-"
                                + slug(service) + "-2026-12-01.pdf";
                        assertThat(policy.termsUrl(service)).isEqualTo(draft);
                        assertThat(TermsDocumentPolicy.isEditorialMinuta(draft)).isTrue();
                        assertThat(policy.isCurrentTerms(service, draft, "2026-12-01")).isFalse();
                        ReceptionConversation selected = policy.selectService(
                                ReceptionConversation.start("blocked-local-" + service, NOW), service, NOW);
                        assertThatThrownBy(() -> policy.presentTerms(selected, List.of(), NOW))
                                .isInstanceOf(TermsApprovalPendingException.class)
                                .hasMessageContaining("minuta");
                        ReceptionConversation legacy = selected.presentTerms(NOW);
                        assertThatThrownBy(() -> policy.acceptTerms(legacy, "aceito os termos", NOW))
                                .isInstanceOf(TermsApprovalPendingException.class);
                    }
                });

        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
            Map<String, ServiceCatalogItem> canonical = canonicalCatalog();
            for (String service : SERVICES) {
                String catalogResource = canonical.get(service).termsResource();
                assertThat(policy.termsUrl(service)).isEqualTo(catalogResource);
                assertThat(TermsDocumentPolicy.isEditorialMinuta(catalogResource)).isFalse();
                assertThat(policy.isCurrentTerms(service, catalogResource, FUTURE_VERSION)).isFalse();
                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("blocked-external-" + service, NOW), service, NOW);
                assertThatThrownBy(() -> policy.presentTerms(selected, List.of(), NOW))
                        .isInstanceOf(TermsApprovalPendingException.class)
                        .hasMessageContaining("not explicitly approved");
            }
        });
    }

    @Test
    void divergentApprovedUrlIsNeverAuthorizedInLocalBaseOrExternalCatalog() {
        List<String> externalDivergent = new ArrayList<>();
        List<String> localMixed = new ArrayList<>();
        localMixed.add("spring.profiles.active=poc");
        localMixed.add("urbana.poc.terms-base-url=" + LOCAL_BASE);
        for (int index = 0; index < SERVICES.size(); index++) {
            String service = SERVICES.get(index);
            externalDivergent.addAll(approvalProperties(index, service,
                    "https://divergente.example/termos/decor-" + slug(service) + "-2027-01-15.pdf",
                    FUTURE_VERSION));
            String resource;
            if ("DECOR_INTERIORES".equals(service)) {
                resource = LOCAL_BASE + "/termos/decor-pintura-2027-01-15.pdf";
            } else if ("DECOR_PINTURA".equals(service)) {
                resource = "https://divergente.example/termos/decor-pintura-2027-01-15.pdf";
            } else {
                resource = localResource(service);
            }
            localMixed.addAll(approvalProperties(index, service, resource, FUTURE_VERSION));
        }

        contextRunner.withPropertyValues(externalDivergent.toArray(String[]::new)).run(context -> {
            assertThat(context).hasNotFailed();
            CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
            Map<String, ServiceCatalogItem> canonical = canonicalCatalog();
            for (String service : SERVICES) {
                String divergent = "https://divergente.example/termos/decor-"
                        + slug(service) + "-2027-01-15.pdf";
                assertThat(policy.termsUrl(service)).isEqualTo(canonical.get(service).termsResource());
                assertThat(policy.isCurrentTerms(service, divergent, FUTURE_VERSION)).isFalse();
                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("divergent-external-" + service, NOW), service, NOW);
                assertThatThrownBy(() -> policy.presentTerms(selected, List.of(), NOW))
                        .isInstanceOf(TermsApprovalPendingException.class)
                        .hasMessageContaining("not explicitly approved");
            }
        });

        contextRunner.withPropertyValues(localMixed.toArray(String[]::new)).run(context -> {
            assertThat(context).hasNotFailed();
            CommercialPolicyService policy = context.getBean(CommercialPolicyService.class);
            for (String service : List.of("DECOR_INTERIORES", "DECOR_PINTURA")) {
                String draft = LOCAL_BASE + "/termos/decor-"
                        + slug(service) + "-2026-12-01.pdf";
                assertThat(policy.termsUrl(service)).isEqualTo(draft);
                assertThat(policy.isCurrentTerms(service, draft, "2026-12-01")).isFalse();
                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("divergent-local-" + service, NOW), service, NOW);
                assertThatThrownBy(() -> policy.presentTerms(selected, List.of(), NOW))
                        .isInstanceOf(TermsApprovalPendingException.class)
                        .hasMessageContaining("minuta");
            }
            for (String service : List.of("DECOR_FACHADA", "DECOR_REFORMA")) {
                String expected = localResource(service);
                assertThat(policy.termsUrl(service)).isEqualTo(expected);
                ReceptionConversation selected = policy.selectService(
                        ReceptionConversation.start("valid-local-" + service, NOW), service, NOW);
                ReceptionConversation presented = policy.presentTerms(selected, List.of(), NOW);
                assertThat(presented.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
            }
        });
    }

    @Test
    void springConfigurationRejectsEditorialMinutaApproval() {
        List<String> properties = new ArrayList<>();
        properties.add("spring.profiles.active=poc");
        properties.add("urbana.poc.terms-base-url=" + LOCAL_BASE);
        properties.addAll(approvalProperties(0, "DECOR_INTERIORES",
                LOCAL_BASE + "/termos/decor-interiores-2026-12-01.pdf", "2026-12-01"));

        contextRunner.withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("editorial minuta cannot be configured as an approved definitive document");
        });
    }

    private static List<String> approvalProperties(int index, String service,
                                                   String resource, String version) {
        return List.of(
                "urbana.terms.approved[" + index + "].service-type=" + service,
                "urbana.terms.approved[" + index + "].resource=" + resource,
                "urbana.terms.approved[" + index + "].version=" + version);
    }

    private static Map<String, ServiceCatalogItem> canonicalCatalog() {
        Map<String, ServiceCatalogItem> values = new LinkedHashMap<>();
        ServiceCatalogItem.canonicalCatalog().forEach(item -> values.put(item.type().name(), item));
        return values;
    }

    private static void assertServiceCoherence(CommercialPolicyService policy, ServiceCatalogItem canonical) {
        CommercialPolicyService.ServiceFixture fixture = policy.service(canonical.type().name());
        assertThat(fixture.serviceType()).isEqualTo(canonical.type().name());
        assertThat(fixture.name()).isEqualTo(canonical.name());
        assertThat(fixture.price()).isEqualByComparingTo(canonical.price());
        assertThat(fixture.paymentUrl()).isEqualTo(canonical.paymentResource());
        assertThat(fixture.briefingUrl()).isEqualTo(canonical.briefingResource());
    }

    private static String localResource(String service) {
        return LOCAL_BASE + "/termos/decor-" + slug(service) + "-" + FUTURE_VERSION + ".pdf";
    }

    private static String slug(String service) {
        return service.substring("DECOR_".length()).toLowerCase(Locale.ROOT);
    }
}
