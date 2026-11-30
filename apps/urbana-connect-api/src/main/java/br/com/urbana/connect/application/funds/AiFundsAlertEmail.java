package br.com.urbana.connect.application.funds;

import java.util.List;
import java.util.Objects;

/** Internal operational e-mail. It carries balances only, never customer data or credentials. */
public record AiFundsAlertEmail(List<String> recipients, String subject, String body) {
    public AiFundsAlertEmail {
        recipients = recipients == null ? List.of() : recipients.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .toList();
        if (recipients.isEmpty()) {
            throw new IllegalArgumentException("at least one alert recipient is required");
        }
        if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
            throw new IllegalArgumentException("subject and body are required");
        }
    }
}
