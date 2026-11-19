package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.operator.OperatorEmail;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SmtpOperatorEmailGatewayTest {
    @Test
    void sendsTheInternalNotificationOnlyToTheConfiguredOperatorRecipient() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        SmtpOperatorEmailGateway gateway = new SmtpOperatorEmailGateway(
                mailSender, "arquiteta@example.test", "urba@example.test");

        gateway.send(new OperatorEmail("Urbana Connect — atendimento humano aguardando", "Corpo interno"));

        ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captured.capture());
        assertThat(captured.getValue().getTo()).containsExactly("arquiteta@example.test");
        assertThat(captured.getValue().getFrom()).isEqualTo("urba@example.test");
        assertThat(captured.getValue().getSubject()).contains("atendimento humano");
        assertThat(captured.getValue().getText()).isEqualTo("Corpo interno");
    }
}
