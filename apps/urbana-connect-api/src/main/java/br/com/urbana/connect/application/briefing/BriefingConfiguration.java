package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentDisposalGateway;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent.MongoMinorConsentDisposalGateway;
import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAccessGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.infrastructure.briefing.LocalBriefingFileStorage;
import br.com.urbana.connect.infrastructure.mail.SmtpBriefingReviewNotifier;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.MongoBriefingAccessGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.MongoBriefingAttachmentGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.MongoBriefingDraftGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.MongoBriefingRetentionGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.SpringDataBriefingAccessChallengeRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.SpringDataBriefingAccessSessionRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.SpringDataBriefingAttachmentRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.SpringDataBriefingDraftRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.SpringDataBriefingRetentionRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoChannelAddressGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataChannelAddressRepository;
import br.com.urbana.connect.interfaces.rest.MetaWebhookSignatureFilter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * T04/T05 wiring. Production architect identity is intentionally not guessed:
 * the default authenticator denies every request. Only an explicit local
 * simulated mode is accepted for demonstration, with a separate credential
 * namespace. Briefing review e-mail is off by default and never carries
 * customer content.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@EnableConfigurationProperties(BriefingProperties.class)
public class BriefingConfiguration {

    @Bean
    public BriefingDraftGateway briefingDraftGateway(SpringDataBriefingDraftRepository repository,
                                                     MongoTemplate template) {
        return new MongoBriefingDraftGateway(repository, template);
    }

    @Bean
    public BriefingAttachmentGateway briefingAttachmentGateway(
            SpringDataBriefingAttachmentRepository repository, MongoTemplate template) {
        return new MongoBriefingAttachmentGateway(repository, template);
    }

    @Bean
    public BriefingRetentionGateway briefingRetentionGateway(
            SpringDataBriefingRetentionRepository repository, MongoTemplate template) {
        return new MongoBriefingRetentionGateway(repository, template);
    }

    @Bean
    public BriefingAccessGateway briefingAccessGateway(
            SpringDataBriefingAccessChallengeRepository challenges,
            SpringDataBriefingAccessSessionRepository sessions,
            MongoTemplate template) {
        return new MongoBriefingAccessGateway(challenges, sessions, template);
    }

    @Bean
    public BriefingFileStorage briefingFileStorage(BriefingProperties properties) {
        return new LocalBriefingFileStorage(properties.getStorageDir());
    }

    @Bean
    public BriefingFormCatalog briefingFormCatalog() {
        return new BriefingFormCatalog();
    }

    /**
     * The briefing must verify the real WhatsApp sender even when the Hermes
     * POC switch is off. When Hermes is on, its configuration owns this bean;
     * the conditional keeps exactly one gateway in either mode.
     */
    @Bean
    @ConditionalOnExpression(HermesReception.DISABLED)
    public ChannelAddressGateway briefingChannelAddressGateway(
            SpringDataChannelAddressRepository repository) {
        return new MongoChannelAddressGateway(repository);
    }

    @Bean
    public BriefingAccessService briefingAccessService(BriefingPageService locator,
                                                       BriefingAccessGateway access,
                                                       BriefingRetentionGateway retentions,
                                                       ObjectProvider<ChannelAddressGateway> addresses,
                                                       BriefingProperties properties, Clock clock,
                                                       @Value("${hermes.poc.enabled:false}") boolean simulatorEnabled,
                                                       Environment environment) {
        boolean localSimulator = simulatorEnabled && environment.acceptsProfiles(Profiles.of("poc & !hml & !prod"));
        return new BriefingAccessService(locator, access, retentions,
                Optional.ofNullable(addresses.getIfAvailable()), properties, clock, localSimulator);
    }

    @Bean
    public BriefingDraftService briefingDraftService(BriefingDraftGateway drafts,
                                                     BriefingAttachmentGateway attachments,
                                                     BriefingRetentionGateway retentions,
                                                     BriefingFileStorage storage,
                                                     CommercialPolicyService catalog,
                                                     BriefingFormCatalog forms,
                                                     BriefingProperties properties,
                                                     ObjectProvider<BriefingReviewNotifier> notifier,
                                                     ObjectProvider<BriefingCorrectionNotifier> correctionNotifier,
                                                     ObjectProvider<OperationalNoticeService> operationalNotices,
                                                     Clock clock) {
        BriefingDraftService service = new BriefingDraftService(drafts, attachments, retentions, storage, catalog,
                forms, properties, Optional.ofNullable(notifier.getIfAvailable()),
                Optional.ofNullable(correctionNotifier.getIfAvailable()), clock);
        operationalNotices.ifAvailable(service::setOperationalNotices);
        return service;
    }

    @Bean
    public MinorConsentDisposalGateway minorConsentDisposalGateway(MongoTemplate template, ExclusiveOperation operations) {
        return new MongoMinorConsentDisposalGateway(template, operations);
    }

    @Bean
    public BriefingRetentionService briefingRetentionService(BriefingDraftGateway drafts,
                                                             BriefingAttachmentGateway attachments,
                                                             BriefingRetentionGateway retentions,
                                                              BriefingFileStorage storage,
                                                              BriefingProperties properties,
                                                              MinorConsentDisposalGateway minorConsentDisposal,
                                                              Clock clock) {
        BriefingRetentionService service =
                new BriefingRetentionService(drafts, attachments, retentions, storage, properties, clock);
        service.setMinorConsentDisposal(minorConsentDisposal);
        return service;
    }

    /**
     * Final retention operations are a separate default-off identity. A
     * missing token denies every approval, and startup fails if the destructive
     * operations console is enabled without a credential.
     */
    @Bean
    public RetentionOperationsAuthenticator retentionOperationsAuthenticator(
            BriefingProperties properties) {
        BriefingProperties.Retention retention = properties.getRetention();
        if (retention.isOperationsEnabled() && retention.getOperationsToken().isBlank()) {
            throw new IllegalStateException(
                    "urbana.briefing.retention.operations-token is required when retention operations are enabled");
        }
        return new RetentionOperationsAuthenticator(retention.getOperationsToken(),
                retention.getOperationsPrincipalId());
    }

    /**
     * Local, non-customer-facing correction notice simulator. The real
     * WhatsApp template dispatch is owned by the notice-dispatch ticket and
     * must not be inferred here.
     */
    @Bean
    @ConditionalOnProperty(name = "urbana.briefing.correction-notifications.mode",
            havingValue = "simulated")
    public BriefingCorrectionNotifier briefingCorrectionNotifier() {
        return new LocalSimulatedBriefingCorrectionNotifier();
    }

    /**
     * Internal review notice. It is a separate switch from the operator panel
     * and fails startup when enabled without a recipient, so a half-configured
     * deployment cannot silently drop the architect's notice.
     */
    @Bean
    @ConditionalOnProperty(name = "urbana.briefing.review-notifications.enabled", havingValue = "true")
    public BriefingReviewNotifier briefingReviewNotifier(BriefingProperties properties,
                                                         JavaMailSender mailSender,
                                                         @Value("${spring.mail.username:}") String sender) {
        BriefingProperties.ReviewNotifications notifications = properties.getReviewNotifications();
        return new SmtpBriefingReviewNotifier(mailSender, notifications.getRecipient(), sender,
                properties.getReviewBaseUrl());
    }

    @Bean
    @ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
    public BriefingInboundVerifier briefingInboundVerifier(BriefingAccessService access) {
        return new BriefingInboundVerifier(access);
    }

    /**
     * Private briefing authentication means the WhatsApp webhook can create a
     * browser session, so its payload must be signed by Meta. The secret is a
     * separate Meta App Secret; the GET challenge verify token is not reused.
     * When the secret is absent the filter rejects before any side effect.
     */
    @Bean
    @ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
    public MetaWebhookSignatureFilter metaWebhookSignatureFilter(
            @Value("${whatsapp.webhook.app-secret:}") String appSecret) {
        return new MetaWebhookSignatureFilter(true, appSecret);
    }

    @Bean
    public BriefingArchitectAuthenticator briefingArchitectAuthenticator(
            BriefingProperties properties,
            @Value("${operator.panel.api-token:}") String operatorToken) {
        BriefingProperties.Architect architect = properties.getArchitect();
        String mode = architect.getMode() == null ? "deny" : architect.getMode().trim().toLowerCase(Locale.ROOT);
        if ("deny".equals(mode) || mode.isBlank()) {
            return new DenyAllBriefingArchitectAuthenticator();
        }
        if (!"local-simulated".equals(mode)) {
            throw new IllegalStateException(
                    "unsupported urbana.briefing.architect.mode; supported values are deny and local-simulated");
        }
        String defaultArchitect = properties.getDefaultArchitectId();
        if (defaultArchitect == null || defaultArchitect.isBlank()) {
            throw new IllegalStateException(
                    "urbana.briefing.default-architect-id is required for local simulated briefing identity");
        }
        Map<String, BriefingArchitectPrincipal> byToken = new LinkedHashMap<>();
        Map<String, String> seenIds = new LinkedHashMap<>();
        for (BriefingProperties.Principal configured : architect.getPrincipals()) {
            if (configured == null || configured.getId() == null || configured.getId().isBlank()
                    || configured.getToken() == null || configured.getToken().isBlank()) {
                continue;
            }
            String id = configured.getId().trim();
            String token = configured.getToken().trim();
            if (seenIds.putIfAbsent(id, token) != null) {
                throw new IllegalStateException("duplicate local briefing architect id: " + id);
            }
            if (byToken.putIfAbsent(token, new BriefingArchitectPrincipal(id, id)) != null) {
                throw new IllegalStateException("duplicate local briefing architect credential");
            }
            if (operatorToken != null && !operatorToken.isBlank() && token.equals(operatorToken.trim())) {
                throw new IllegalStateException(
                        "briefing architect credentials must not reuse the operator panel token");
            }
        }
        if (!seenIds.containsKey(defaultArchitect.trim())) {
            throw new IllegalStateException(
                    "urbana.briefing.default-architect-id must identify a configured local principal");
        }
        return new LocalSimulatedBriefingArchitectAuthenticator(byToken);
    }
}
