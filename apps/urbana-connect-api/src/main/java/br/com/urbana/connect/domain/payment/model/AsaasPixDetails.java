package br.com.urbana.connect.domain.payment.model;

import java.time.Instant;

public record AsaasPixDetails(String payload, String encodedImage, Instant expiresAt) {
    public static final AsaasPixDetails EMPTY = new AsaasPixDetails(null, null, null);

    public boolean usableAt(Instant now) {
        return payload != null && !payload.isBlank() && encodedImage != null && !encodedImage.isBlank()
                && (expiresAt == null || now.isBefore(expiresAt));
    }
}
