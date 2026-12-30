package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.HermesSessionService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.operator.MongoOperatorConversationReturnStore;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoAgentSessionLinkGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoCustomerFactGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataAgentSessionLinkRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataCustomerFactRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.client.RestClient;

import java.time.Clock;

/**
 * Wiring for the session-authenticated return to Urba. It is active only when
 * individual operator identity is enabled; the legacy shared-token panel keeps
 * its own wiring when identity is off.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorConversationReturnConfiguration {

    @Bean
    public OperatorConversationReturnStore operatorConversationReturnStore(MongoTemplate template) {
        return new MongoOperatorConversationReturnStore(template);
    }

    @Bean
    public OperatorConversationReturnService operatorConversationReturnService(
            ReceptionConversationGateway conversations,
            ReceptionTranscriptGateway transcript,
            HumanAttendanceGateway attendance,
            OperatorConversationReturnStore store,
            OperatorConversationResumeProvider provider,
            OperatorConversationLock locks,
            ObjectProvider<Clock> clocks) {
        return new OperatorConversationReturnService(conversations, transcript, attendance, store,
                provider, locks, clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    OperatorConversationResumeProvider operatorConversationResumeProvider(
            ObjectProvider<HermesResumeGateway> resumeGateway,
            ObjectProvider<HermesSessionService> hermesSessions,
            ObjectProvider<CustomerFactGateway> facts,
            ObjectProvider<ChannelAddressGateway> addresses,
            ObjectProvider<WhatsAppMessageGateway> whatsapp,
            ObjectProvider<AiFundsGate> aiFundsGate) {
        return new OperatorConversationResumeProvider(
                resumeGateway.getIfAvailable(), hermesSessions.getIfAvailable(),
                facts.getIfAvailable(), addresses.getIfAvailable(), whatsapp.getIfAvailable(),
                aiFundsGate.getIfAvailable());
    }

    /**
     * When the Hermes POC adapter is off, the individual panel still needs the
     * real session/resume ports and fact reader to return a conversation to
     * Urba. They use the same internal Hermes endpoints and Mongo collections as
     * the POC adapter, without enabling its simulator routes or workers.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnExpression("${operator.identity.enabled:false} && " + HermesReception.DISABLED)
    static class IdentityHermesWiring {
        @Bean
        public AgentSessionLinkGateway operatorHermesSessionLinkGateway(
                SpringDataAgentSessionLinkRepository repository, MongoTemplate template) {
            return new MongoAgentSessionLinkGateway(repository, template);
        }

        @Bean
        public HermesSessionsGateway operatorHermesSessionsGateway(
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
        public CustomerFactGateway operatorCustomerFactGateway(
                SpringDataCustomerFactRepository repository) {
            return new MongoCustomerFactGateway(repository);
        }

        @Bean
        public HermesSessionService operatorHermesSessionService(
                @Qualifier("operatorHermesSessionsGateway") HermesSessionsGateway sessions,
                @Qualifier("operatorHermesSessionLinkGateway") AgentSessionLinkGateway links,
                ObjectProvider<Clock> clocks) {
            return new HermesSessionService(sessions, links,
                    clocks.getIfAvailable(Clock::systemUTC));
        }
    }
}
