package br.com.urbana.connect.domain.conversation.port.out;

import br.com.urbana.connect.domain.servicecatalog.model.ServiceCatalogItem;

import java.util.List;

public interface WhatsAppMessageGateway {

    void sendTextMessage(String phoneNumber, String bodyText);

    /** Sends a credential without recording the body in the message history. */
    default void sendPrivateTextMessage(String phoneNumber, String bodyText) {
        throw new UnsupportedOperationException("private WhatsApp delivery is unavailable");
    }

    void sendGreeting(String phoneNumber);

    void sendGuidedTriageOptions(String phoneNumber, List<ServiceCatalogItem> availableServices);

    void sendDirectTriageOptions(String phoneNumber, List<ServiceCatalogItem> availableServices);

    void sendServicePresentation(String phoneNumber, ServiceCatalogItem selectedService);

    void sendTermsOfUse(String phoneNumber);

    void sendPaymentMethodOptions(String phoneNumber);

    void sendPaymentLink(String phoneNumber, ServiceCatalogItem selectedService);

    void sendClosingMessage(String phoneNumber);

    void sendHumanHandoffAcknowledgement(String phoneNumber);

    void sendUnknownInputFallback(String phoneNumber);
}
