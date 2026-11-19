package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Document(collection = "payment_events")
public class PaymentEventDocument {
    @Id
    private String eventId;
    private String provider;
    private String providerChargeId;
    private String eventType;
    private String providerStatus;
    private BigDecimal value;
    private String externalReference;
    private String payloadHash;
    private Instant receivedAt;
}
