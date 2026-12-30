package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHumanAttendanceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OperatorPanelConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OperatorPanelConfiguration.class)
            .withBean(SpringDataHumanAttendanceRepository.class,
                    () -> mock(SpringDataHumanAttendanceRepository.class))
            .withBean(MongoTemplate.class, () -> mock(MongoTemplate.class))
            .withBean(ReceptionConversationGateway.class, () -> mock(ReceptionConversationGateway.class))
            .withBean(ReceptionTranscriptGateway.class, () -> mock(ReceptionTranscriptGateway.class))
            .withBean(ChannelAddressGateway.class, () -> mock(ChannelAddressGateway.class))
            .withBean(WhatsAppMessageGateway.class, () -> mock(WhatsAppMessageGateway.class))
            .withBean(ReceptionOrchestrator.class, () -> mock(ReceptionOrchestrator.class))
            .withBean(HermesResumeGateway.class, () -> mock(HermesResumeGateway.class))
            .withBean(ReceptionTurnCoordinator.class, ReceptionTurnCoordinator::new);

    @Test
    void staysOffUnlessBothThePanelAndReceptionFlowAreEnabled() {
        runner.run(context -> assertThat(context).doesNotHaveBean(OperatorPanelService.class));
    }

    @Test
    void wiresTheServiceOnlyForAnExplicitlyEnabledPanel() {
        runner.withPropertyValues("operator.panel.enabled=true", "hermes.poc.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(OperatorPanelService.class));
    }

    @Test
    void doesNotWireTheLegacyPanelFromTheChannelAlone() {
        runner.withPropertyValues("operator.panel.enabled=true", "hermes.channel.enabled=true",
                        "hermes.poc.enabled=false", "operator.identity.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(OperatorPanelService.class));
    }
}
