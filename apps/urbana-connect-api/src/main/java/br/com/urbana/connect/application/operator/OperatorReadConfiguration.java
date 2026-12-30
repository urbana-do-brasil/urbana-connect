package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.operator.MongoOperatorAccountReleaseStore;
import br.com.urbana.connect.infrastructure.persistence.mongodb.operator.MongoOperatorConversationLock;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoHumanAttendanceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHumanAttendanceRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Clock;

/**
 * Read-side wiring for the individual-session panel. It works with the Hermes
 * simulation disabled and supplies the attendance and transcript repositories
 * that the legacy panel configuration used to own.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorReadConfiguration {

    @Bean
    public HumanAttendanceGateway humanAttendanceGateway(SpringDataHumanAttendanceRepository repository,
                                                         MongoTemplate template) {
        return new MongoHumanAttendanceGateway(repository, template);
    }

    @Bean
    @ConditionalOnExpression(HermesReception.DISABLED)
    public ReceptionTranscriptGateway receptionTranscriptGateway(SpringDataReceptionMessageRepository repository) {
        return new MongoReceptionTranscriptGateway(repository);
    }

    @Bean
    public OperatorConversationQueryService operatorConversationQueryService(
            ReceptionConversationGateway conversations,
            ReceptionTranscriptGateway transcript,
            HumanAttendanceGateway attendance,
            OperatorIdentity identity,
            ObjectProvider<Clock> clocks) {
        return new OperatorConversationQueryService(conversations, transcript, attendance, identity,
                clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    public OperatorConversationOwnershipService operatorConversationOwnershipService(
            ReceptionConversationGateway conversations,
            HumanAttendanceGateway attendance,
            ObjectProvider<Clock> clocks) {
        return new OperatorConversationOwnershipService(conversations, attendance,
                clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    public OperatorLegacyAttendanceReconciliation operatorLegacyAttendanceReconciliation(
            ReceptionConversationGateway conversations,
            HumanAttendanceGateway attendance,
            ObjectProvider<Clock> clocks) {
        return new OperatorLegacyAttendanceReconciliation(conversations, attendance,
                clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    public OperatorConversationLock operatorConversationLock(MongoTemplate template,
                                                             ObjectProvider<Clock> clocks) {
        return new MongoOperatorConversationLock(template,
                clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    public OperatorAccountReleaseStore operatorAccountReleaseStore(MongoTemplate template) {
        return new MongoOperatorAccountReleaseStore(template);
    }

    @Bean
    public OperatorConversationMutationGuard operatorConversationMutationGuard(
            OperatorConversationLock locks,
            HumanAttendanceGateway attendance) {
        return new OperatorConversationMutationGuard(locks, attendance);
    }

    @Bean
    public OperatorConversationReleaseService operatorConversationReleaseService(
            ReceptionConversationGateway conversations,
            HumanAttendanceGateway attendance,
            OperatorConversationLock locks,
            OperatorAccountReleaseStore jobs,
            ObjectProvider<Clock> clocks) {
        return new OperatorConversationReleaseService(conversations, attendance, locks, jobs,
                clocks.getIfAvailable(Clock::systemUTC));
    }
}
