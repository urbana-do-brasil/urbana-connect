package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import br.com.urbana.connect.domain.scheduling.port.out.SchedulingLinkSender;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.MongoApprovedBriefingReader;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.MongoUnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.SpringDataUnitSchedulingHandoffRepository;
import br.com.urbana.connect.infrastructure.scheduling.DisabledSchedulingLinkSender;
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
 * T08 wiring is default-off. Enabling it validates the authoritative booking
 * link at startup. No outbound provider is instantiated: the default transport
 * rejects with {@code DELIVERY_NOT_CONFIGURED}, and #78 replaces the port when
 * authorized WhatsApp notices are enabled.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@ConditionalOnProperty(name = "urbana.scheduling.enabled", havingValue = "true")
@EnableConfigurationProperties(SchedulingProperties.class)
@EnableScheduling
public class SchedulingConfiguration {

    @Bean
    public UnitSchedulingHandoffGateway unitSchedulingHandoffGateway(
            SpringDataUnitSchedulingHandoffRepository repository, MongoTemplate template) {
        return new MongoUnitSchedulingHandoffGateway(repository, template);
    }

    @Bean
    public ApprovedBriefingReader approvedBriefingReader(MongoTemplate template) {
        return new MongoApprovedBriefingReader(template);
    }

    @Bean
    public SchedulingMessageRenderer schedulingMessageRenderer() {
        return new DefaultSchedulingMessageRenderer();
    }

    @Bean
    public SchedulingHandoffService schedulingHandoffService(
            UnitSchedulingHandoffGateway handoffs,
            ApprovedBriefingReader approvedBriefings,
            ReceptionConversationGateway conversations,
            ObjectProvider<ReceptionTranscriptGateway> transcript,
            ObjectProvider<SpringDataReceptionMessageRepository> receptionMessages,
            ChannelAddressGateway addresses,
            CommercialPolicyService catalog,
            ObjectProvider<SchedulingLinkSender> sender,
            SchedulingMessageRenderer renderer,
            SchedulingProperties properties,
            ObjectProvider<AiFundsGate> fundsGate,
            Clock clock) {
        SchedulingLinkSender resolvedSender = sender.getIfAvailable(DisabledSchedulingLinkSender::new);
        ReceptionTranscriptGateway resolvedTranscript = transcript.getIfAvailable();
        if (resolvedTranscript == null) {
            SpringDataReceptionMessageRepository repository = receptionMessages.getIfAvailable();
            if (repository != null) {
                resolvedTranscript = new MongoReceptionTranscriptGateway(repository);
            }
        }
        BooleanSupplier fundsAllowed = () -> {
            AiFundsGate gate = fundsGate.getIfAvailable();
            return gate == null || gate.paidInferenceAllowed();
        };
        return new SchedulingHandoffService(handoffs, approvedBriefings, conversations,
                resolvedTranscript, addresses, catalog, resolvedSender, renderer, properties,
                fundsAllowed, clock);
    }

    @Bean
    @ConditionalOnProperty(name = "urbana.scheduling.scheduler-enabled",
            havingValue = "true", matchIfMissing = true)
    public SchedulingReconciliationScheduler schedulingReconciliationScheduler(
            SchedulingHandoffService service) {
        return new SchedulingReconciliationScheduler(service);
    }
}
