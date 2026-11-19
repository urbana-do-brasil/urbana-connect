package br.com.urbana.connect.domain.payment.model;

import java.time.Instant;

/** Provider-created Pix charge. The provider id is the only authoritative association key. */
public record AsaasPixCharge(
        String providerChargeId,
        String providerStatus,
        String invoiceUrl,
        String pixPayload,
        String pixEncodedImage,
        Instant pixExpiresAt) {

    public AsaasPixCharge {
        if (providerChargeId == null || providerChargeId.isBlank()) {
            throw new IllegalArgumentException("providerChargeId must not be blank");
        }
    }
}
