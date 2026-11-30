package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.briefing.BriefingReviewNotice;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SmtpBriefingReviewNotifierTest {
    private static final Instant SUBMITTED_AT = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void sendsOnePrivatePanelLinkWithoutCustomerContent() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        SmtpBriefingReviewNotifier notifier = new SmtpBriefingReviewNotifier(
                mailSender, "arquiteta@example.test", "urba@example.test",
                "https://painel.urbana.test/");

        notifier.notifySubmitted(new BriefingReviewNotice("briefing-1", "Decor Interiores", SUBMITTED_AT));

        ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captured.capture());
        SimpleMailMessage message = captured.getValue();
        assertThat(message.getTo()).containsExactly("arquiteta@example.test");
        assertThat(message.getFrom()).isEqualTo("urba@example.test");
        assertThat(message.getSubject()).contains("briefing", "revisão");
        assertThat(message.getText())
                .contains("https://painel.urbana.test/painel/revisao?briefingId=briefing-1",
                        "Decor Interiores", SUBMITTED_AT.toString())
                .doesNotContain("Sala", "3.5", "foto", "5511999999999")
                .doesNotContain("respostas=");
    }

    @Test
    void refusesToStartWithoutRecipientOrPanelBaseUrl() {
        JavaMailSender mailSender = mock(JavaMailSender.class);

        assertThatThrownBy(() -> new SmtpBriefingReviewNotifier(mailSender, " ", "urba@example.test",
                "https://painel.urbana.test/"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("recipient");
        assertThatThrownBy(() -> new SmtpBriefingReviewNotifier(mailSender, "arquiteta@example.test", "",
                " "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("review-base-url");
    }
}
