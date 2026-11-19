package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import org.springframework.dao.DuplicateKeyException;

public final class MongoPaymentEventGateway implements PaymentEventGateway {
    private final SpringDataPaymentEventRepository repository;

    public MongoPaymentEventGateway(SpringDataPaymentEventRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean recordIfAbsent(PaymentEventRecord event) {
        PaymentEventDocument document = new PaymentEventDocument();
        document.setEventId(event.eventId());
        document.setProvider(event.provider());
        document.setProviderChargeId(event.providerChargeId());
        document.setEventType(event.eventType());
        document.setProviderStatus(event.providerStatus());
        document.setValue(event.value());
        document.setExternalReference(event.externalReference());
        document.setPayloadHash(event.payloadHash());
        document.setReceivedAt(event.receivedAt());
        try {
            repository.insert(document);
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }
}
