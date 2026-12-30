package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;

import java.util.Collection;
import java.util.List;

/**
 * Fictitious terms approvals used only by tests. Kept under src/test so no
 * fixture URL, draft PDF or test version can become operational configuration.
 */
public final class TestTermsDocuments {
    public static final String FIXTURE_VERSION = "v1";
    private static final List<String> SERVICES = List.of(
            "DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA");

    private TestTermsDocuments() {
    }

    public static TermsDocumentPolicy policy() {
        return policy(FIXTURE_VERSION);
    }

    public static TermsDocumentPolicy policy(String version) {
        return TermsDocumentPolicy.of(SERVICES.stream()
                .map(service -> new TermsDocumentPolicy.ApprovedDocument(
                        service, fixtureResource(service), version))
                .toList());
    }

    public static CommercialPolicyService service() {
        return new CommercialPolicyService(policy());
    }

    public static CommercialPolicyService service(Collection<CommercialPolicyService.ServiceFixture> catalog) {
        return new CommercialPolicyService(catalog, policy());
    }

    public static TermsAcceptanceUseCase acceptance(TermsConsentAuditGateway audits) {
        return new TermsAcceptanceUseCase(audits, policy());
    }

    public static TermsAcceptanceUseCase acceptance(TermsConsentAuditGateway audits,
                                                    ReceptionConversationGateway conversations) {
        return new TermsAcceptanceUseCase(audits, conversations, policy());
    }

    public static String fixtureResource(String service) {
        return "https://fixtures.urbana.local/terms/decor-"
                + service.substring("DECOR_".length()).toLowerCase(java.util.Locale.ROOT);
    }
}
