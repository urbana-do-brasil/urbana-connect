package br.com.urbana.connect.domain.scheduling.model;

/**
 * Unit-specific context handed to the outbound notification seam. It carries
 * no briefing answers, measurements, attachments or customer name. The
 * transport port is intentionally small so paid WhatsApp templates (#78) stay
 * outside this slice.
 */
public record SchedulingLinkMessage(
        String phoneNumber,
        String bookingUrl,
        String briefingId,
        long briefingRevision,
        String contractingUnitId,
        String serviceName,
        String environmentName) {

    public SchedulingLinkMessage {
        phoneNumber = require(phoneNumber, "phoneNumber");
        bookingUrl = require(bookingUrl, "bookingUrl");
        briefingId = require(briefingId, "briefingId");
        if (briefingRevision < 0) {
            throw new IllegalArgumentException("briefingRevision must not be negative");
        }
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        serviceName = require(serviceName, "serviceName");
        environmentName = environmentName == null || environmentName.isBlank()
                ? null : environmentName.trim();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
