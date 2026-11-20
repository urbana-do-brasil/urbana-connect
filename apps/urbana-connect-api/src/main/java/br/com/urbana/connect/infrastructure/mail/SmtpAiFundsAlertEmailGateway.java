package br.com.urbana.connect.infrastructure.mail;

import br.com.urbana.connect.application.funds.AiFundsAlertEmail;
import br.com.urbana.connect.application.funds.AiFundsAlertEmailGateway;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

/** SMTP transport for internal balance notices; never used for customer messages. */
public final class SmtpAiFundsAlertEmailGateway implements AiFundsAlertEmailGateway {
    private final JavaMailSender mailSender;
    private final String sender;

    public SmtpAiFundsAlertEmailGateway(JavaMailSender mailSender, String sender) {
        this.mailSender = mailSender;
        this.sender = sender == null ? "" : sender.trim();
    }

    @Override
    public void send(AiFundsAlertEmail email) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (!sender.isBlank()) {
            message.setFrom(sender);
        }
        message.setTo(email.recipients().toArray(String[]::new));
        message.setSubject(email.subject());
        message.setText(email.body());
        mailSender.send(message);
    }
}
