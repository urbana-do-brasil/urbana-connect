package br.com.urbana.connect.domain.reception.model;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable idempotency identity for one transition into HUMAN mode. */
public final class HumanHandoffIds {
    private HumanHandoffIds() {
    }

    public static String idempotencyKey(String conversationId, long version) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        String material = conversationId + ":" + version;
        return UUID.nameUUIDFromBytes(material.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
