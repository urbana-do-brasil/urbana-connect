package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoHumanAttendanceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHumanAttendanceRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Clock;

/**
 * Wires the legacy authorized panel only when both the reception flow and
 * panel are explicitly enabled and the individual operator identity is off.
 * Enabling individual identity moves reads to the session-authenticated
 * controller and keeps the shared-token surface isolated until the swap.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("${operator.panel.enabled:false} && ${hermes.poc.enabled:false} "
        + "&& !${operator.identity.enabled:false}")
public class OperatorPanelConfiguration {

    @Bean
    public HumanAttendanceGateway humanAttendanceGateway(SpringDataHumanAttendanceRepository repository,
                                                         MongoTemplate template) {
        return new MongoHumanAttendanceGateway(repository, template);
    }

    @Bean
    public OperatorPanelService operatorPanelService(ReceptionConversationGateway conversations,
                                                     ReceptionTranscriptGateway transcript,
                                                     HumanAttendanceGateway attendance,
                                                     ChannelAddressGateway addresses,
                                                     WhatsAppMessageGateway whatsapp,
                                                     ReceptionOrchestrator orchestrator,
                                                     HermesResumeGateway resumeGateway,
                                                     ReceptionTurnCoordinator coordinator) {
        return new OperatorPanelService(conversations, transcript, attendance, addresses, whatsapp,
                orchestrator, resumeGateway, coordinator, Clock.systemUTC());
    }
}
