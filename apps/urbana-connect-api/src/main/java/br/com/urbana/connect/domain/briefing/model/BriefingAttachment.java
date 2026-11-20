package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.Objects;

/** Private metadata for one customer-uploaded photo or optional video. */
public record BriefingAttachment(
        String id,
        String briefingId,
        BriefingAttachmentKind kind,
        String storageKey,
        String contentType,
        long sizeBytes,
        Instant createdAt,
        long version) {

    public BriefingAttachment {
        id = require(id, "id");
        briefingId = require(briefingId, "briefingId");
        kind = Objects.requireNonNull(kind, "kind");
        storageKey = require(storageKey, "storageKey");
        contentType = require(contentType, "contentType");
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be positive");
        }
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
