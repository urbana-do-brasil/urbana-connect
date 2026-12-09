package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.operator.OperatorEmail;
import br.com.urbana.connect.application.operator.OperatorEmailGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** SMTP transport for internal operator notices; not for customer communication. */
@Component
@ConditionalOnProperty(name = "operator.panel.notifications.enabled", havingValue = "true")
public final class SmtpOperatorEmailGateway implements OperatorEmailGateway {
    private final JavaMailSender mailSender;
    private final String recipient;
    private final String sender;

    public SmtpOperatorEmailGateway(JavaMailSender mailSender,
                                    @Value("${operator.panel.notifications.recipient:}") String recipient,
                                    @Value("${operator.panel.notifications.sender:${spring.mail.username:}}") String sender) {
        this.mailSender = mailSender;
        this.recipient = recipient == null ? "" : recipient.trim();
        this.sender = sender == null ? "" : sender.trim();
        if (this.recipient.isBlank()) {
            throw new IllegalStateException(
                    "operator.panel.notifications.recipient must be configured when internal notifications are enabled");
        }
    }

    @Override
    public void send(OperatorEmail email) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (!sender.isBlank()) {
            message.setFrom(sender);
        }
        message.setTo(recipient);
        message.setSubject(email.subject());
        message.setText(email.body());
        mailSender.send(message);
    }
}
