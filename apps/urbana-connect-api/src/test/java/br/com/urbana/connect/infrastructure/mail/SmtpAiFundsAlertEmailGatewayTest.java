package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.funds.AiFundsAlertEmail;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SmtpAiFundsAlertEmailGatewayTest {

    @Test
    void sendsTheInternalAlertToEveryConfiguredRecipientWithoutCustomerData() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        SmtpAiFundsAlertEmailGateway gateway = new SmtpAiFundsAlertEmailGateway(
                mailSender, "no-reply@urbana.test");

        gateway.send(new AiFundsAlertEmail(List.of("responsavel@test.local", "ceo@test.local"),
                "Urbana Connect — saldo OpenRouter baixo", "Saldo restante: US$ 0.50"));

        ArgumentCaptor<SimpleMailMessage> message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(message.capture());
        assertThat(message.getValue().getFrom()).isEqualTo("no-reply@urbana.test");
        assertThat(message.getValue().getTo()).containsExactly("responsavel@test.local", "ceo@test.local");
        assertThat(message.getValue().getSubject()).contains("saldo OpenRouter");
        assertThat(message.getValue().getText()).contains("US$ 0.50");
    }
}
