package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoContractingOrderGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoHandoffConfirmationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionConversationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoTermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataContractingOrderRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHandoffConfirmationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionConversationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataTermsConsentAuditRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Reception state shared by the POC adapter and the payment slice. Keeping
 * these beans unconditional (outside the Hermes POC switch) lets the Pix flow
 * read the same accepted-terms evidence as the conversation.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@EnableConfigurationProperties(TermsProperties.class)
public class ReceptionCoreConfiguration {

    @Bean
    public ReceptionConversationGateway receptionConversationGateway(
            SpringDataReceptionConversationRepository repository, MongoTemplate template) {
        return new MongoReceptionConversationGateway(repository, template);
    }

    @Bean
    public TermsConsentAuditGateway termsConsentAuditGateway(
            SpringDataTermsConsentAuditRepository repository, MongoTemplate template) {
        return new MongoTermsConsentAuditGateway(repository, template);
    }

    @Bean
    public ContractingOrderGateway contractingOrderGateway(
            SpringDataContractingOrderRepository repository, MongoTemplate template) {
        return new MongoContractingOrderGateway(repository, template);
    }

    @Bean
    public HandoffConfirmationGateway handoffConfirmationGateway(
            SpringDataHandoffConfirmationRepository repository, MongoTemplate template) {
        return new MongoHandoffConfirmationGateway(repository, template);
    }

    @Bean
    public TermsDocumentPolicy termsDocumentPolicy(TermsProperties properties) {
        return TermsDocumentPolicy.of(properties.approvedDocuments());
    }

    @Bean
    public TermsAcceptanceUseCase termsAcceptanceUseCase(TermsConsentAuditGateway audits,
                                                         ReceptionConversationGateway conversations,
                                                         TermsDocumentPolicy termsDocumentPolicy) {
        return new TermsAcceptanceUseCase(audits, conversations, termsDocumentPolicy);
    }

    @Bean
    public CommercialPolicyService commercialPolicyService(Environment environment,
            @Value("${urbana.poc.terms-base-url:}") String localTermsBaseUrl,
            TermsDocumentPolicy termsDocumentPolicy) {
        return environment.acceptsProfiles(Profiles.of("poc & !hml & !prod"))
                ? new CommercialPolicyService(localTermsBaseUrl, termsDocumentPolicy)
                : new CommercialPolicyService(termsDocumentPolicy);
    }
}
