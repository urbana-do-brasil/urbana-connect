package br.com.urbana.connect.domain.notice.model;

/**
 * One channel payload. It carries only the unit label, the required locator or
 * calendar link and the template identity. Briefing answers, measurements,
 * attachments and customer names are never part of it.
 */
public record OutboundNotice(
        NoticeKind kind,
        String phoneNumber,
        NoticeDeliveryMode deliveryMode,
        String body,
        String templateName,
        String templateLanguage,
        java.util.List<String> templateParameters) {

    public OutboundNotice {
        if (kind == null) {
            throw new IllegalArgumentException("kind is required");
        }
        if (phoneNumber == null || phoneNumber.isBlank()) {
            throw new IllegalArgumentException("phoneNumber must not be blank");
        }
        if (deliveryMode == null) {
            throw new IllegalArgumentException("deliveryMode is required");
        }
        body = body == null ? "" : body;
        templateParameters = templateParameters == null
                ? java.util.List.of() : java.util.List.copyOf(templateParameters);
        if (deliveryMode == NoticeDeliveryMode.FREE_TEXT) {
            if (body.isBlank()) {
                throw new IllegalArgumentException("free text requires a body");
            }
            if (templateName != null && !templateName.isBlank()) {
                throw new IllegalArgumentException("free text cannot carry a template name");
            }
        } else {
            if (templateName == null || templateName.isBlank()) {
                throw new IllegalArgumentException("a template send requires its approved name");
            }
            if (templateLanguage == null || templateLanguage.isBlank()) {
                throw new IllegalArgumentException("a template send requires its language");
            }
        }
    }

    /** Never include this record in logs: it contains the recipient and locator. */
    @Override
    public String toString() {
        return "OutboundNotice[kind=" + kind + ", deliveryMode=" + deliveryMode + "]";
    }
}
