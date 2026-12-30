package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.application.security.PrivateLinkCode;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.infrastructure.persistence.mongodb.MongoExclusiveOperation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.reception.PrivateLinkDelivery;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalFormGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.payment.asaas.DisabledAsaasPaymentGateway;
import br.com.urbana.connect.infrastructure.payment.asaas.HttpAsaasPaymentGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoBriefingReleaseNoticeGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoFiscalFormGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoFiscalProfileGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoJointChargeGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoPaymentChargeGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoPaymentEventGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataBriefingReleaseNoticeRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataFiscalFormRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataFiscalProfileRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataJointChargeRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataPaymentChargeRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataPaymentEventRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/**
 * Payment wiring is always present so the default-off flag is enforced in one
 * place. No Asaas HTTP client is constructed unless the integration is both
 * enabled and configured for the http transport.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentConfiguration {

    @Bean
    public PaymentChargeGateway paymentChargeGateway(SpringDataPaymentChargeRepository repository,
                                                     MongoTemplate template) {
        return new MongoPaymentChargeGateway(repository, template);
    }

    @Bean
    public PaymentEventGateway paymentEventGateway(SpringDataPaymentEventRepository repository) {
        return new MongoPaymentEventGateway(repository);
    }

    @Bean
    public BriefingReleaseNoticeGateway briefingReleaseNoticeGateway(
            SpringDataBriefingReleaseNoticeRepository repository) {
        return new MongoBriefingReleaseNoticeGateway(repository);
    }

    @Bean
    public JointChargeGateway jointChargeGateway(SpringDataJointChargeRepository repository,
                                                 MongoTemplate template) {
        return new MongoJointChargeGateway(repository, template);
    }

    @Bean
    @ConditionalOnExpression(HermesReception.FISCAL)
    public FiscalReviewService fiscalReviewService(FiscalProfileGateway profiles, FiscalDataService fiscal,
            AsaasPaymentGateway asaas, ReceptionConversationGateway conversations,
            ReceptionTurnCoordinator turns, ChannelAddressGateway addresses, ReceptionTranscriptGateway transcript,
            WhatsAppMessageGateway whatsapp, Clock paymentClock) {
        var notice = new FiscalReleaseNotice(addresses, transcript, whatsapp, paymentClock);
        return new FiscalReviewService(profiles, fiscal, asaas, conversations, turns, notice, paymentClock);
    }

    @Bean
    public FiscalProfileGateway fiscalProfileGateway(
            SpringDataFiscalProfileRepository repository) {
        return new MongoFiscalProfileGateway(repository);
    }

    @Bean
    public FiscalFormGateway fiscalFormGateway(SpringDataFiscalFormRepository repository,
                                               MongoTemplate template) {
        return new MongoFiscalFormGateway(repository, template);
    }

    @Bean
    public FiscalFormService fiscalFormService(FiscalFormGateway forms, FiscalDataService fiscalData,
                                               Clock paymentClock,
                                               @Value("${urbana.payments.fiscal-form.page-base-url:}")
                                               String pageBaseUrl,
                                               @Value("${urbana.payments.fiscal-form.ttl:24h}")
                                               String ttl,
                                                @Value("${urbana.private-links.code-secret:}")
                                                String codeSecret, Environment environment) {
        return new FiscalFormService(forms, fiscalData, paymentClock, pageBaseUrl,
                DurationStyle.detectAndParse(ttl), PrivateLinkCode.configuredSecret(codeSecret, environment));
    }

    @Bean
    public PrivatePixCheckout privatePixCheckout(FiscalFormService forms, ObjectProvider<OpenOrderService> orders,
                                                 ExclusiveOperation operations, PaymentChargeGateway charges,
                                                 JointChargeGateway jointCharges, AsaasPaymentGateway asaas,
                                                 Clock paymentClock) {
        return new PrivatePixCheckout(forms, orders::getIfAvailable, operations, charges, jointCharges, asaas, paymentClock);
    }

    @Bean
    public ExclusiveOperation exclusiveOperation(MongoTemplate template) {
        return new MongoExclusiveOperation(template);
    }

    @Bean
    public Clock paymentClock() {
        return Clock.systemUTC();
    }

    @Bean
    public FiscalDataService fiscalDataService(FiscalProfileGateway profiles,
                                               AsaasPaymentGateway gateway,
                                               ReceptionConversationGateway conversations,
                                               ObjectProvider<MinorConsentGate> minorConsent,
                                               ObjectProvider<MinorConsentRequestGateway> minorRequests,
                                               ObjectProvider<ContractingOrderGateway> orders,
                                               ObjectProvider<ChannelAddressGateway> addresses,
                                               Clock paymentClock) {
        FiscalDataService service = new FiscalDataService(profiles, gateway, conversations, paymentClock);
        MinorConsentGate gate = minorConsent.getIfAvailable();
        MinorConsentRequestGateway requests = minorRequests.getIfAvailable();
        if (gate != null && requests != null) {
            service.setMinorConsent(gate, requests);
        }
        orders.ifAvailable(service::setContractingOrders);
        addresses.ifAvailable(service::setChannelAddresses);
        return service;
    }

    @Bean
    public AsaasPaymentGateway asaasPaymentGateway(PaymentProperties properties,
                                                   RestClient.Builder restClientBuilder) {
        PaymentProperties.Asaas asaas = properties.getAsaas();
        if (asaas.isEnabled() && "http".equalsIgnoreCase(asaas.getTransport())) {
            return new HttpAsaasPaymentGateway(restClientBuilder, asaas.getBaseUrl(), asaas.getApiKey(),
                    asaas.getUserAgent(), asaas.getTimeout(), asaas.getProxyUrl());
        }
        return new DisabledAsaasPaymentGateway();
    }

    @Bean
    public PixCheckoutService pixCheckoutService(PaymentProperties properties,
                                                 ReceptionConversationGateway conversations,
                                                 TermsAcceptanceUseCase termsAcceptance,
                                                 CommercialPolicyService policy,
                                                 PaymentChargeGateway charges,
                                                 BriefingReleaseNoticeGateway notices,
                                                 AsaasPaymentGateway gateway,
                                                  FiscalDataService fiscalData,
                                                  ExclusiveOperation operations,
                                                  ObjectProvider<JointChargeGateway> jointCharges,
                                                 ObjectProvider<ContractingOrderGateway> orders,
                                                 ObjectProvider<BriefingLocatorVault> locatorVault,
                                                 Clock paymentClock) {
        PixCheckoutService service = new PixCheckoutService(properties, conversations, termsAcceptance,
                policy, charges, notices, gateway, paymentClock);
        locatorVault.ifAvailable(service::setBriefingLocatorVault);
        service.setFiscalDataService(fiscalData);
        service.setOperations(operations);
        jointCharges.ifAvailable(service::setJointCharges);
        orders.ifAvailable(service::setContractingOrders);
        return service;
    }

    @Bean
    public JointChargeService jointChargeService(PaymentProperties properties,
                                                 ReceptionConversationGateway conversations,
                                                 TermsConsentAuditGateway audits,
                                                 CommercialPolicyService policy,
                                                 JointChargeGateway jointCharges,
                                                 AsaasPaymentGateway gateway,
                                                 FiscalDataService fiscalData,
                                                 ObjectProvider<BriefingLocatorVault> locatorVault,
                                                 ObjectProvider<MinorConsentGate> minorConsent,
                                                 ObjectProvider<MinorConsentRequestGateway> minorRequests,
                                                  ObjectProvider<ContractingOrderGateway> orders,
                                                  ExclusiveOperation operations,
                                                  PaymentChargeGateway unitCharges,
                                                  Clock paymentClock) {
        JointChargeService service = new JointChargeService(properties, conversations, audits, policy,
                jointCharges, gateway, paymentClock);
        locatorVault.ifAvailable(service::setBriefingLocatorVault);
        service.setFiscalDataService(fiscalData);
        MinorConsentGate gate = minorConsent.getIfAvailable();
        MinorConsentRequestGateway requests = minorRequests.getIfAvailable();
        if (gate != null && requests != null) {
            service.setMinorConsent(gate, requests);
        }
        orders.ifAvailable(service::setContractingOrders);
        service.setOperations(operations);
        service.setUnitCharges(unitCharges);
        return service;
    }

    @Bean
    public OrderPaymentRouter orderPaymentRouter(PixCheckoutService pixCheckout,
                                                 JointChargeService jointChargeService,
                                                 PaymentChargeGateway charges,
                                                 JointChargeGateway jointCharges,
                                                 AsaasPaymentGateway asaas,
                                                 ReceptionConversationGateway conversations,
                                                 Clock paymentClock) {
        return new OrderPaymentRouter(pixCheckout, jointChargeService, charges, jointCharges,
                asaas, conversations, paymentClock);
    }

    @Bean
    public AsaasWebhookService asaasWebhookService(PaymentEventGateway events,
                                                   PaymentChargeGateway charges,
                                                   ReceptionConversationGateway conversations,
                                                   CommercialPolicyService policy,
                                                   BriefingReleaseNoticeGateway notices,
                                                   JointChargeGateway jointCharges,
                                                    AsaasPaymentGateway asaas,
                                                    ObjectProvider<ContractingOrderGateway> orders,
                                                    ObjectProvider<OperationalNoticeService> operationalNotices,
                                                    ObjectProvider<PrivateLinkDelivery> simulatorDelivery,
                                                    BriefingLinkDeliveryService briefingLinks,
                                                   Clock paymentClock, Environment environment) {
        AsaasWebhookService service = new AsaasWebhookService(events, charges, conversations, policy,
                notices, paymentClock, jointCharges, asaas);
        operationalNotices.ifAvailable(service::setOperationalNotices);
        orders.ifAvailable(service::setContractingOrders);
        if (environment.acceptsProfiles(Profiles.of("poc & !hml & !prod"))) {
            simulatorDelivery.ifAvailable(delivery -> service.setSimulatorDelivery(delivery, briefingLinks));
        }
        return service;
    }

    @Bean
    public BriefingPageService briefingPageService(PaymentChargeGateway charges,
                                                   JointChargeGateway jointCharges) {
        return new BriefingPageService(charges, jointCharges);
    }

    @Bean
    public BriefingLinkDeliveryService briefingLinkDeliveryService(
            ReceptionConversationGateway conversations,
            PaymentChargeGateway charges,
            JointChargeGateway jointCharges,
            PaymentProperties properties,
            ObjectProvider<BriefingLocatorVault> locatorVault,
            ObjectProvider<BriefingRetentionGateway> retentions,
            ObjectProvider<ContractingOrderGateway> orders) {
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(
                conversations, charges, jointCharges, properties);
        locatorVault.ifAvailable(service::setBriefingLocatorVault);
        retentions.ifAvailable(service::setBriefingRetentionGateway);
        orders.ifAvailable(service::setContractingOrders);
        return service;
    }
}
