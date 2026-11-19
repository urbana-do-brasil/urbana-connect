package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Document(collection = "payment_charges")
public class PaymentChargeDocument {
    @Id
    private String id;
    private String provider;
    @Indexed(unique = true, sparse = true)
    private String providerChargeId;
    private String conversationId;
    private String contactId;
    @Indexed(unique = true, partialFilter = "{ 'current': true }")
    private String contractingUnitId;
    private String serviceType;
    private String termsPresentationId;
    private String termsResource;
    private BigDecimal expectedAmount;
    private String billingType;
    private PaymentChargeStatus status;
    private boolean current;
    private String externalReference;
    @Indexed(unique = true)
    private String idempotencyKey;
    private String invoiceUrl;
    private String pixPayload;
    private String pixEncodedImage;
    private Instant pixExpiresAt;
    private String providerStatus;
    @Indexed(unique = true, sparse = true)
    private String briefingTokenHash;
    private boolean requiresHumanReview;
    private String reviewReason;
    private String supersededByChargeId;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant releasedAt;
    private long version;
}
