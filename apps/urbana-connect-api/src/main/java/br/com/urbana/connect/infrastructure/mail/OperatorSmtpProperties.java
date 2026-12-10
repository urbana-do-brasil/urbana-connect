package br.com.urbana.connect.infrastructure.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@ConfigurationProperties("operator.panel.notifications.smtp")
public record OperatorSmtpProperties(String host, @DefaultValue("587") int port,
                                     String username, String password,
                                     String proxyHost, @DefaultValue("3128") int proxyPort) {
    JavaMailSender senderOr(JavaMailSender fallback) {
        if (host == null || host.isBlank()) {
            return fallback;
        }
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setUsername(username);
        sender.setPassword(password);
        var settings = sender.getJavaMailProperties();
        settings.setProperty("mail.smtp.auth", "true");
        settings.setProperty("mail.smtp.auth.mechanisms", "LOGIN");
        settings.setProperty("mail.smtp.starttls.enable", "true");
        settings.setProperty("mail.smtp.starttls.required", "true");
        settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        settings.setProperty("mail.smtp.connectiontimeout", "5000");
        settings.setProperty("mail.smtp.timeout", "5000");
        settings.setProperty("mail.smtp.writetimeout", "5000");
        if (proxyHost != null && !proxyHost.isBlank()) {
            settings.setProperty("mail.smtp.proxy.host", proxyHost);
            settings.setProperty("mail.smtp.proxy.port", Integer.toString(proxyPort));
        }
        return sender;
    }
}
