package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.port.out.AiFundsAlertStore;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.RestClient;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AiFundsConfigurationTest {

    private final AiFundsConfiguration configuration = new AiFundsConfiguration();

    @Test
    void wiresTheDefaultOffGatewaysAndScheduler() {
        AiFundsProperties properties = new AiFundsProperties();
        properties.setAlertRecipients(java.util.List.of("ops@example.test"));

        assertThat(configuration.aiFundsStateGateway(mock(
                br.com.urbana.connect.infrastructure.persistence.mongodb.funds.SpringDataAiFundsStateRepository.class)))
                .isNotNull();
        assertThat(configuration.aiFundsAlertStore(mock(
                br.com.urbana.connect.infrastructure.persistence.mongodb.funds.SpringDataAiFundsAlertRepository.class)))
                .isNotNull();
        assertThat(configuration.aiFundsAlertEmailGateway(mock(JavaMailSender.class), "bot@example.test"))
                .isNotNull();
        assertThat(configuration.aiFundsAlertNotifier(mock(AiFundsAlertStore.class),
                mock(AiFundsAlertEmailGateway.class), properties)).isNotNull();
        assertThat(configuration.aiFundsGate(mock(AiFundsStateGateway.class))).isNotNull();
        assertThat(configuration.aiFundsMonitorService(mock(AiFundsBalanceGateway.class),
                mock(AiFundsStateGateway.class), mock(AiFundsAlertNotifier.class), Clock.systemUTC(),
                properties)).isNotNull();
        assertThat(configuration.aiFundsMonitoringScheduler(mock(AiFundsMonitorService.class)))
                .isNotNull();
    }

    @Test
    void rejectsATransportThatIsNotTheReadOnlyHttpQuery() {
        AiFundsProperties properties = new AiFundsProperties();
        properties.setTransport("purchase");

        assertThatThrownBy(() -> configuration.aiFundsBalanceGateway(properties,
                RestClient.builder(), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("unsupported urbana.ai-funds.transport: purchase");
    }
}
