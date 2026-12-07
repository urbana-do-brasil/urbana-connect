package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.application.security.PrivateLinkCode;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import org.springframework.core.env.Environment;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent.MongoMinorConsentAcceptanceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent.MongoMinorConsentRequestGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent.SpringDataMinorConsentAcceptanceRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent.SpringDataMinorConsentRequestRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Clock;

/**
 * Wires the private minors consent independently from the checkout classes. The
 * charge gate is exported as its own bean so the payment slice can depend on
 * {@link MinorConsentGate} without importing this configuration or the page.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@EnableConfigurationProperties(MinorConsentProperties.class)
public class MinorConsentConfiguration {

    @Bean
    public MinorConsentRequestGateway minorConsentRequestGateway(
            SpringDataMinorConsentRequestRepository repository, MongoTemplate template) {
        return new MongoMinorConsentRequestGateway(repository, template);
    }

    @Bean
    public MinorConsentAcceptanceGateway minorConsentAcceptanceGateway(
            SpringDataMinorConsentAcceptanceRepository repository) {
        return new MongoMinorConsentAcceptanceGateway(repository);
    }

    @Bean
    public MinorConsentTermsCatalog minorConsentTermsCatalog(MinorConsentProperties properties) {
        return new ClasspathMinorConsentTermsCatalog(properties.getTermsVersion(),
                properties.getTermsResource());
    }

    @Bean
    public MinorConsentGate minorConsentGate(MinorConsentAcceptanceGateway acceptances,
                                             BriefingRetentionGateway retentions,
                                             MinorConsentTermsCatalog terms) {
        return new MinorConsentGateService(acceptances, retentions, terms);
    }

    @Bean
    public MinorConsentService minorConsentService(ReceptionConversationGateway conversations,
                                                   ContractingOrderGateway orders,
                                                   MinorConsentRequestGateway requests,
                                                   MinorConsentAcceptanceGateway acceptances,
                                                   BriefingRetentionGateway retentions,
                                                   MinorConsentTermsCatalog terms,
                                                   MinorConsentProperties properties,
                                                    Clock clock, Environment environment,
                                                    ExclusiveOperation operations) {
        MinorConsentService service = new MinorConsentService(conversations, orders, requests, acceptances, retentions, terms,
                 properties, clock, PrivateLinkCode.configuredSecret(properties.getCodeSecret(), environment));
        service.setOperations(operations);
        return service;
    }
}
