package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Data
@Document(collection = "joint_charges")
public class JointChargeDocument {
    @Id
    private String id;
    private String provider;
    @Indexed(unique = true, sparse = true)
    private String providerChargeId;
    @Indexed(unique = true, partialFilter = "{ 'current': true, 'status': { '$in': ['PENDING_CREATION', 'AWAITING_PAYMENT', 'REVIEW_REQUIRED'] } }")
    private String contactId;
    private String conversationId;
    private List<JointChargeItemDocument> items;
    private BigDecimal expectedAmount;
    private String billingType;
    private JointChargeStatus status;
    private boolean current;
    private String externalReference;
    @Indexed(unique = true)
    private String idempotencyKey;
    private String invoiceUrl;
    private String pixPayload;
    private String pixEncodedImage;
    private Instant pixExpiresAt;
    private String providerStatus;
    private BigDecimal paidAmount;
    private Instant paidAt;
    private boolean requiresHumanReview;
    private String reviewReason;
    private String supersededByChargeId;
    @Indexed
    private Instant createdAt;
    private Instant updatedAt;
    private Instant releasedAt;
    private long version;
}
