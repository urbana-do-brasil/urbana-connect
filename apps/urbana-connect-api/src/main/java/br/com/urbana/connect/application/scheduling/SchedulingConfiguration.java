package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.MongoApprovedBriefingReader;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.MongoUnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling.SpringDataUnitSchedulingHandoffRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/**
 * T08 wiring is default-off. Enabling it validates the authoritative booking
 * link at startup. All outbound delivery is claimed by the T09 notice outbox;
 * without it the handoff stays queued with an explicit reason.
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
    public SchedulingHandoffService schedulingHandoffService(
            UnitSchedulingHandoffGateway handoffs,
            ApprovedBriefingReader approvedBriefings,
            CommercialPolicyService catalog,
            SchedulingProperties properties,
            ObjectProvider<OperationalNoticeService> operationalNotices,
            Clock clock) {
        SchedulingHandoffService service = new SchedulingHandoffService(handoffs,
                approvedBriefings, catalog, properties, clock);
        operationalNotices.ifAvailable(service::setOperationalNotices);
        return service;
    }

    @Bean
    @ConditionalOnProperty(name = "urbana.scheduling.scheduler-enabled",
            havingValue = "true", matchIfMissing = true)
    public SchedulingReconciliationScheduler schedulingReconciliationScheduler(
            SchedulingHandoffService service) {
        return new SchedulingReconciliationScheduler(service);
    }
}
