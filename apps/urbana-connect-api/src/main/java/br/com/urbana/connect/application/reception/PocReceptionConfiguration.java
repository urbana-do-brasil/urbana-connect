package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.application.operator.NotifyingHumanHandoffGateway;
import br.com.urbana.connect.application.operator.OperatorEmailGateway;
import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.application.payment.BriefingLinkDeliveryService;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.payment.OrderPaymentRouter;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffService;
import br.com.urbana.connect.application.reception.tools.DomainToolService;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanHandoffNotificationGateway;
import br.com.urbana.connect.domain.reception.port.out.ActiveTurnLeaseGateway;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.DomainToolInvocationGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.PocPendingEventGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoActiveTurnLeaseGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoAgentSessionLinkGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoChannelAddressGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoDomainToolInvocationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoCustomerFactGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoHumanHandoffNotificationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTurnGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoPocPendingEventGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataActiveTurnLeaseRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataAgentSessionLinkRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataChannelAddressRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataDomainToolInvocationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataCustomerFactRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHumanHandoffNotificationRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionTurnRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataPocPendingEventRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/** Hermes reception wiring shared by the local simulator and the WhatsApp POC route. */
@Configuration
@EnableScheduling
@ConditionalOnExpression(HermesReception.ENABLED)
public class PocReceptionConfiguration {

    @Bean
    public AgentSessionLinkGateway agentSessionLinkGateway(SpringDataAgentSessionLinkRepository repository,
                                                           MongoTemplate template) {
        return new MongoAgentSessionLinkGateway(repository, template);
    }

    @Bean
    public ActiveTurnLeaseGateway activeTurnLeaseGateway(SpringDataActiveTurnLeaseRepository repository,
                                                        MongoTemplate template) {
        return new MongoActiveTurnLeaseGateway(repository, template);
    }

    @Bean
    public DomainToolInvocationGateway domainToolInvocationGateway(
            SpringDataDomainToolInvocationRepository repository) {
        return new MongoDomainToolInvocationGateway(repository);
    }

    @Bean
    public OpenOrderService openOrderService(CommercialPolicyService policy,
                                             ContractingOrderGateway orders,
                                             ReceptionConversationGateway conversations,
                                             TermsConsentAuditGateway audits,
                                             CustomerFactGateway facts,
                                             ObjectProvider<OrderPaymentRouter> payments,
                                             ObjectProvider<PixCheckoutService> pixCheckout,
                                             ObjectProvider<FiscalDataService> fiscalData,
                                             ObjectProvider<ExclusiveOperation> operations) {
        OpenOrderService service = new OpenOrderService(policy, orders, conversations, audits,
                facts, Clock.systemUTC());
        payments.ifAvailable(service::setPaymentRouter);
        pixCheckout.ifAvailable(service::setPixCheckoutService);
        fiscalData.ifAvailable(service::setFiscalDataService);
        operations.ifAvailable(service::setOperations);
        return service;
    }

    @Bean
    public DomainToolService statefulDomainToolService(CommercialPolicyService policy,
                                                       ReceptionConversationGateway conversations,
                                                       CustomerFactGateway facts,
                                                       ReceptionTranscriptGateway transcript,
                                                       TermsAcceptanceUseCase termsAcceptance,
                                                       ObjectProvider<PixCheckoutService> pixCheckout,
                                                       ObjectProvider<FiscalDataService> fiscalData,
                                                       ObjectProvider<FiscalFormService> fiscalForms,
                                                       ObjectProvider<MinorConsentService> minorConsent,
                                                        ObjectProvider<OpenOrderService> openOrders,
                                                        ObjectProvider<br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway> handoffConfirmations,
                                                        PrivateLinkDelivery privateLinks,
                                                       @Qualifier("notifyingHandoffGateway")
                                                       HumanHandoffNotificationGateway handoffNotifications) {
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts, transcript);
        tools.setTermsAcceptanceUseCase(termsAcceptance);
        tools.setPixCheckoutService(pixCheckout.getIfAvailable());
        fiscalData.ifAvailable(tools::setFiscalDataService);
        fiscalForms.ifAvailable(tools::setFiscalFormService);
        minorConsent.ifAvailable(tools::setMinorConsentService);
        tools.setPrivateLinkDelivery(privateLinks);
        openOrders.ifAvailable(tools::setOpenOrderService);
        tools.setHumanHandoffNotificationGateway(handoffNotifications);
        handoffConfirmations.ifAvailable(tools::setHandoffConfirmationGateway);
        return tools;
    }

    @Bean
    public PrivateLinkDelivery privateLinkDelivery(ChannelAddressGateway addresses,
                                                 ReceptionTranscriptGateway transcript,
                                                 WhatsAppMessageGateway whatsapp) {
        return new PrivateLinkDelivery(addresses, transcript, whatsapp, Clock.systemUTC());
    }

    @Bean("notifyingHandoffGateway")
    public HumanHandoffNotificationGateway notifyingHandoffGateway(
            ObjectProvider<SpringDataHumanHandoffNotificationRepository> repository,
            ObjectProvider<OperatorEmailGateway> email,
            @Value("${operator.panel.base-url:}") String panelBaseUrl) {
        SpringDataHumanHandoffNotificationRepository storeRepository = repository.getIfAvailable();
        HumanHandoffNotificationGateway store = storeRepository == null
                ? null : new MongoHumanHandoffNotificationGateway(storeRepository);
        return new NotifyingHumanHandoffGateway(store, email.getIfAvailable(), panelBaseUrl);
    }

    /**
     * Hermes mode owns the channel address gateway. The briefing configuration
     * only defines its fallback when this whole configuration is off, so the
     * two beans never coexist; the marker keeps static analysis deterministic.
     */
    @Bean
    @Primary
    public ChannelAddressGateway channelAddressGateway(SpringDataChannelAddressRepository repository) {
        return new MongoChannelAddressGateway(repository);
    }

    @Bean
    public ActiveTurnLeaseService activeTurnLeaseService(ActiveTurnLeaseGateway gateway,
                                                         @Value("${hermes.sessions.lease-ttl:240s}") String ttl) {
        return new ActiveTurnLeaseService(gateway, Clock.systemUTC(), DurationStyle.detectAndParse(ttl));
    }

    @Bean
    public DomainToolInvocationUseCase domainToolInvocationUseCase(
            ActiveTurnLeaseService leases, DomainToolInvocationGateway invocations,
            DomainToolService tools, ReceptionConversationGateway conversations, ReceptionMetrics metrics) {
        return new DomainToolInvocationUseCase(leases, invocations, tools, Clock.systemUTC(), conversations, metrics);
    }

    @Bean
    public CustomerFactGateway customerFactGateway(SpringDataCustomerFactRepository repository) {
        return new MongoCustomerFactGateway(repository);
    }

    @Bean
    public ReturningCustomerService returningCustomerService(CustomerFactGateway facts,
                                                             CommercialPolicyService policy) {
        return new ReturningCustomerService(facts, policy, Clock.systemUTC());
    }

    @Bean
    public ReceptionTranscriptGateway receptionTranscriptGateway(SpringDataReceptionMessageRepository repository) {
        return new MongoReceptionTranscriptGateway(repository);
    }

    @Bean
    public ReceptionTurnGateway receptionTurnGateway(SpringDataReceptionTurnRepository repository) {
        return new MongoReceptionTurnGateway(repository);
    }

    @Bean
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public PocPendingEventGateway pocPendingEventGateway(SpringDataPocPendingEventRepository repository,
                                                         MongoTemplate template) {
        return new MongoPocPendingEventGateway(repository, template);
    }

    @Bean
    public ReceptionTurnCoordinator receptionTurnCoordinator(ReceptionTranscriptGateway transcript,
                                                             ReceptionTurnGateway turns) {
        return new ReceptionTurnCoordinator(transcript, turns);
    }

    @Bean
    public NonProspectPolicy nonProspectPolicy() {
        return new NonProspectPolicy();
    }

    @Bean
    public ReceptionMetrics receptionMetrics() {
        return new ReceptionMetrics();
    }

    @Bean
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public MessageBatcher messageBatcher() {
        return new MessageBatcher();
    }

    @Bean
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public MediaNormalizationService mediaNormalizationService() {
        return new MediaNormalizationService();
    }

    @Bean
    public HermesSessionsGateway hermesSessionsGateway(
            RestClient.Builder builder,
            @Value("${hermes.sessions.base-url:http://127.0.0.1:8642}") String baseUrl,
            @Value("${hermes.sessions.api-server-key:}") String apiKey,
            @Value("${hermes.sessions.model:openai/gpt-5.6-luna}") String model,
            @Value("${hermes.sessions.reasoning-effort:max}") String reasoningEffort,
            @Value("${hermes.sessions.timeout:180s}") String timeout) {
        return new HttpHermesSessionsGateway(builder, baseUrl, apiKey, model, reasoningEffort,
                DurationStyle.detectAndParse(timeout));
    }

    @Bean
    public HermesSessionService hermesSessionService(HermesSessionsGateway sessions,
                                                     AgentSessionLinkGateway links) {
        return new HermesSessionService(sessions, links);
    }

    @Bean
    public ReceptionTurnReconciliationService receptionTurnReconciliationService(
            HermesSessionService hermes, ReceptionConversationGateway conversations,
            ReceptionTranscriptGateway transcript, ReceptionTurnGateway turns,
            ActiveTurnLeaseService leases, CommercialPolicyService policy,
            TermsAcceptanceUseCase termsAcceptance, DomainToolInvocationGateway invocations,
            ObjectProvider<NoticePreferenceService> noticePreferences) {
        return new ReceptionTurnReconciliationService(hermes, conversations, transcript, turns,
                Clock.systemUTC(), new ReceptionTurnReconciliationService.Dependencies(
                        leases, policy, termsAcceptance, invocations, noticePreferences.getIfAvailable()));
    }

    @Bean
    public ReceptionOrchestrator receptionOrchestrator(
            HermesSessionService hermes, ReceptionConversationGateway conversations,
            CustomerFactGateway facts, ReceptionTranscriptGateway transcript,
            ReceptionTurnGateway turns, CommercialPolicyService policy,
            ReceptionTurnCoordinator coordinator, ActiveTurnLeaseService leases,
            DomainToolInvocationGateway invocations, ReceptionMetrics metrics,
            ReturningCustomerService returningCustomers, NonProspectPolicy nonProspectPolicy,
            TermsAcceptanceUseCase termsAcceptance,
            @Qualifier("notifyingHandoffGateway")
            HumanHandoffNotificationGateway handoffNotifications,
            ObjectProvider<AiFundsGate> aiFundsGate,
            ObjectProvider<NoticePreferenceService> noticePreferences,
             ObjectProvider<BriefingLinkDeliveryService> briefingLinks,
             ObjectProvider<SchedulingHandoffService> schedulingHandoffs,
             ContractingOrderGateway contractingOrders,
             PrivateLinkDelivery privateLinks,
             ObjectProvider<br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway> handoffConfirmations,
            @Value("${hermes.poc.delay-threshold:5s}") String delayThreshold) {
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(hermes, conversations, facts, transcript, turns,
                policy, coordinator, leases, invocations, Clock.systemUTC(), metrics, returningCustomers,
                nonProspectPolicy, DurationStyle.detectAndParse(delayThreshold));
        orchestrator.setTermsAcceptanceUseCase(termsAcceptance);
        orchestrator.setHumanHandoffNotificationGateway(handoffNotifications);
        aiFundsGate.ifAvailable(orchestrator::setAiFundsGate);
        noticePreferences.ifAvailable(orchestrator::setNoticePreferenceService);
        briefingLinks.ifAvailable(orchestrator::setBriefingLinkDeliveryService);
        schedulingHandoffs.ifAvailable(orchestrator::setSchedulingHandoffLookup);
        orchestrator.setContractingOrderGateway(contractingOrders);
        orchestrator.setPrivateLinkDelivery(privateLinks);
        handoffConfirmations.ifAvailable(orchestrator::setHandoffConfirmationGateway);
        return orchestrator;
    }

    @Bean
    public HermesWebhookMessageHandler hermesWebhookMessageHandler(
            ReceptionOrchestrator orchestrator, WhatsAppMessageGateway whatsapp,
            ObjectProvider<ChannelAddressGateway> addresses) {
        return new HermesWebhookMessageHandler(orchestrator, whatsapp, addresses.getIfAvailable());
    }

    @Bean(initMethod = "recover", destroyMethod = "close")
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public PocReceptionWorker pocReceptionWorker(ReceptionOrchestrator orchestrator,
                                                 PocPendingEventGateway pendingEvents,
            ReceptionTurnReconciliationService reconciliation,
                                                @Value("${hermes.poc.worker-parallelism:4}") int parallelism,
                                                 @Value("${hermes.poc.claim-ttl:240s}") String claimTtl) {
        return new PocReceptionWorker(orchestrator, pendingEvents, reconciliation, parallelism,
                Clock.systemUTC(), DurationStyle.detectAndParse(claimTtl));
    }

    @Bean
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public PocReceptionIngress pocReceptionIngress(ReceptionOrchestrator orchestrator,
                                                   MessageBatcher batcher,
                                                   MediaNormalizationService mediaNormalizationService,
                                                   PocPendingEventGateway pendingEvents,
                                                   PocReceptionWorker worker) {
        return new PocReceptionIngress(orchestrator, batcher, mediaNormalizationService,
                pendingEvents, worker, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(name = "hermes.poc.enabled", havingValue = "true")
    public PocReceptionBatchFlushScheduler pocReceptionBatchFlushScheduler(PocReceptionIngress ingress,
                                                                            PocReceptionWorker worker) {
        return new PocReceptionBatchFlushScheduler(ingress, worker, Clock.systemUTC());
    }
}
