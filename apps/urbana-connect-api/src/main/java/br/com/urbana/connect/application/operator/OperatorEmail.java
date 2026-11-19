package br.com.urbana.connect.application.operator;

import java.util.Objects;

/** Internal notification content; deliberately carries no customer data. */
public record OperatorEmail(String subject, String body) {
    public OperatorEmail {
        if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
            throw new IllegalArgumentException("subject and body are required");
        }
        Objects.requireNonNull(subject, "subject");
    }
}
