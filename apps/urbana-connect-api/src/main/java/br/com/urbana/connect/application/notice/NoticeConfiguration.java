package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.notice.DisabledNoticeTransport;
import br.com.urbana.connect.infrastructure.notice.LocatorCipher;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.MongoBriefingLocatorVault;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.MongoNoticePreferenceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.MongoOperationalNoticeGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.SpringDataBriefingLocatorRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.SpringDataNoticePreferenceRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.notice.SpringDataOperationalNoticeRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.util.function.BooleanSupplier;

/**
 * T09 wiring is default-off. Enabling notices requires an explicit encrypted
 * locator key; the only transport provided here is a rejecting fake, so no
 * paid message is activated by configuration alone.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@ConditionalOnProperty(name = "urbana.notices.enabled", havingValue = "true")
@EnableConfigurationProperties(NoticeProperties.class)
@EnableScheduling
public class NoticeConfiguration {

    @Bean
    public NoticePreferenceGateway noticePreferenceGateway(
            SpringDataNoticePreferenceRepository repository, MongoTemplate template) {
        return new MongoNoticePreferenceGateway(repository, template);
    }

    @Bean
    public OperationalNoticeGateway operationalNoticeGateway(
            SpringDataOperationalNoticeRepository repository, MongoTemplate template) {
        return new MongoOperationalNoticeGateway(repository, template);
    }

    @Bean
    public LocatorCipher locatorCipher(NoticeProperties properties) {
        return new LocatorCipher(properties.getLocatorKey());
    }

    @Bean
    public BriefingLocatorVault briefingLocatorVault(SpringDataBriefingLocatorRepository repository,
                                                     LocatorCipher cipher) {
        return new MongoBriefingLocatorVault(repository, cipher);
    }

    @Bean
    public NoticeTemplateCatalog noticeTemplateCatalog(NoticeProperties properties) {
        return new NoticeTemplateCatalog(properties);
    }

    @Bean
    public NoticeTransport noticeTransport() {
        return new DisabledNoticeTransport();
    }

    @Bean
    public NoticePreferenceService noticePreferenceService(NoticePreferenceGateway preferences,
                                                           ReceptionConversationGateway conversations) {
        return new NoticePreferenceService(preferences, conversations);
    }

    @Bean
    public OperationalNoticeService operationalNoticeService(
            OperationalNoticeGateway notices,
            NoticePreferenceGateway preferences,
            ReceptionConversationGateway conversations,
            ReceptionTranscriptGateway transcript,
            TermsConsentAuditGateway termsAudits,
            ChannelAddressGateway addresses,
            BriefingLocatorVault locators,
            NoticeTransport transport,
            NoticeTemplateCatalog templates,
            CommercialPolicyService catalog,
            NoticeProperties properties,
            ObjectProvider<AiFundsGate> fundsGate,
            Clock clock) {
        BooleanSupplier fundsAllowed = () -> {
            AiFundsGate gate = fundsGate.getIfAvailable();
            return gate == null || gate.paidInferenceAllowed();
        };
        OperationalNoticeService service = new OperationalNoticeService(notices, preferences,
                conversations, transcript, addresses, locators, transport, templates, catalog,
                properties, fundsAllowed, clock);
        service.setTermsConsentAuditGateway(termsAudits);
        return service;
    }

    @Bean
    @ConditionalOnProperty(name = "urbana.notices.dispatch-enabled", havingValue = "true")
    public NoticeDispatchScheduler noticeDispatchScheduler(OperationalNoticeService notices) {
        return new NoticeDispatchScheduler(notices);
    }
}
