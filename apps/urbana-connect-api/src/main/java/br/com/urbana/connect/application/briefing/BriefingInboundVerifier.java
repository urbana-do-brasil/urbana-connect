package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;

import java.util.Objects;

/**
 * Narrow inbound seam for the shared WhatsApp webhook. It only consumes the
 * BRF challenge format; all other messages continue through the chat path.
 */
public final class BriefingInboundVerifier {
    private final BriefingAccessService access;

    public BriefingInboundVerifier(BriefingAccessService access) {
        this.access = Objects.requireNonNull(access, "access");
    }

    public boolean handle(InboundWhatsAppMessage message) {
        Objects.requireNonNull(message, "message");
        return access.verifyWhatsAppMessage(message.phoneNumber(), message.textBody());
    }
}
