package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.briefing.BriefingReviewNotice;
import br.com.urbana.connect.application.briefing.BriefingReviewNotifier;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Internal SMTP notice for the architect review queue. The body carries an
 * opaque internal reference, the catalog service name, the submission time and
 * a private panel link. It never carries customer data, answers, measures or
 * attachments.
 */
public final class SmtpBriefingReviewNotifier implements BriefingReviewNotifier {
    private final JavaMailSender mailSender;
    private final String recipient;
    private final String sender;
    private final String reviewBaseUrl;

    public SmtpBriefingReviewNotifier(JavaMailSender mailSender, String recipient, String sender,
                                      String reviewBaseUrl) {
        this.mailSender = mailSender;
        this.recipient = recipient == null ? "" : recipient.trim();
        this.sender = sender == null ? "" : sender.trim();
        this.reviewBaseUrl = reviewBaseUrl == null ? "" : reviewBaseUrl.trim();
        if (this.recipient.isBlank()) {
            throw new IllegalStateException(
                    "urbana.briefing.review-notifications.recipient must be configured when review e-mail is enabled");
        }
        if (this.reviewBaseUrl.isBlank()) {
            throw new IllegalStateException(
                    "urbana.briefing.review-base-url must be configured when review e-mail is enabled");
        }
    }

    @Override
    public void notifySubmitted(BriefingReviewNotice notice) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (!sender.isBlank()) {
            message.setFrom(sender);
        }
        message.setTo(recipient);
        message.setSubject("Urbana Connect — briefing aguardando revisão");
        message.setText("""
                Um briefing entrou na fila Aguardando revisão da arquiteta.

                Unidade interna: %s
                Serviço: %s
                Enviado em: %s

                Abrir no painel: %s

                Este aviso não contém dados do cliente, respostas, medidas ou anexos.
                """.formatted(notice.briefingId(), notice.serviceName(), notice.submittedAt(),
                reviewUrl(notice.briefingId())));
        mailSender.send(message);
    }

    private String reviewUrl(String briefingId) {
        String base = reviewBaseUrl.endsWith("/")
                ? reviewBaseUrl.substring(0, reviewBaseUrl.length() - 1) : reviewBaseUrl;
        return base + "/painel/revisao?briefingId="
                + URLEncoder.encode(briefingId, StandardCharsets.UTF_8);
    }
}
