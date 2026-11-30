package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoContractingOrderGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionConversationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoTermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataContractingOrderRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionConversationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataTermsConsentAuditRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Reception state shared by the POC adapter and the payment slice. Keeping
 * these beans unconditional (outside the Hermes POC switch) lets the Pix flow
 * read the same accepted-terms evidence as the conversation.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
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
    public TermsAcceptanceUseCase termsAcceptanceUseCase(TermsConsentAuditGateway audits,
                                                         ReceptionConversationGateway conversations) {
        return new TermsAcceptanceUseCase(audits, conversations);
    }

    @Bean
    public CommercialPolicyService commercialPolicyService() {
        return new CommercialPolicyService();
    }
}
