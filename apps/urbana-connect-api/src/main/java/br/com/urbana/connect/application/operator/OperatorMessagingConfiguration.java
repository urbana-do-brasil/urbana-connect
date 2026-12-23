package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.operator.MongoOperatorMessageOperationGateway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Clock;

/**
 * Wires the session-authenticated operator messaging use cases. The legacy
 * shared-token panel is disabled when individual identity is enabled, so this
 * configuration owns the authorized send path independently of Hermes POC.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorMessagingConfiguration {

    @Bean
    public OperatorMessageOperationGateway operatorMessageOperationGateway(MongoTemplate mongo) {
        return new MongoOperatorMessageOperationGateway(mongo);
    }

    @Bean
    public OperatorConversationMessagingService operatorConversationMessagingService(
            ReceptionConversationGateway conversations,
            ReceptionTranscriptGateway transcript,
            HumanAttendanceGateway attendance,
            ChannelAddressGateway addresses,
            WhatsAppMessageGateway whatsapp,
            OperatorMessageOperationGateway operations,
            ObjectProvider<Clock> clocks) {
        return new OperatorConversationMessagingService(conversations, transcript, attendance,
                addresses, whatsapp, operations, clocks.getIfAvailable(Clock::systemUTC));
    }
}
