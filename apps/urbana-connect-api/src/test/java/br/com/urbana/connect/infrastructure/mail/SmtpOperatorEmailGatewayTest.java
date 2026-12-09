package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.operator.OperatorEmail;
import br.com.urbana.connect.application.operator.OperatorEmailGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SmtpOperatorEmailGatewayTest {
    @Test
    void sendsFromTheConfiguredAliasInsteadOfTheSmtpLogin() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        new ApplicationContextRunner()
                .withBean(JavaMailSender.class, () -> mailSender)
                .withUserConfiguration(SmtpOperatorEmailGateway.class)
                .withPropertyValues("operator.panel.notifications.enabled=true",
                        "operator.panel.notifications.recipient=arquiteta@example.test",
                        "operator.panel.notifications.sender=sac@example.test",
                        "spring.mail.username=conta@example.test")
                .run(context -> {
                    context.getBean(OperatorEmailGateway.class).send(new OperatorEmail("Aviso", "Corpo interno"));

                    ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
                    verify(mailSender).send(captured.capture());
                    assertThat(captured.getValue().getFrom()).isEqualTo("sac@example.test");
                });
    }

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
