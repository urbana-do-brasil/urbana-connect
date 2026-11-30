package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.JointChargeItemStatus;
import lombok.Data;
import org.springframework.data.mongodb.core.index.Indexed;

import java.math.BigDecimal;
import java.time.Instant;

@Data
public class JointChargeItemDocument {
    private String itemId;
    private String contractingUnitId;
    private String conversationId;
    private String serviceType;
    private String serviceName;
    private String environmentLabel;
    private String environmentSourceMessageId;
    private String termsPresentationId;
    private String termsResource;
    private String termsVersion;
    private String acceptanceMessageId;
    private String acceptanceEventId;
    private String acceptanceTextExact;
    private Instant acceptedAt;
    private BigDecimal amount;
    @Indexed(unique = true, sparse = true)
    private String briefingTokenHash;
    private JointChargeItemStatus status;
    private boolean requiresHumanReview;
    private String reviewReason;
    private Instant releasedAt;
}
