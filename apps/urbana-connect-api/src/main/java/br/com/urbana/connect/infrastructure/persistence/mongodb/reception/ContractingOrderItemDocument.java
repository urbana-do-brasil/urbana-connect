package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

@Data
public class ContractingOrderItemDocument {
    private String itemId;
    private String serviceType;
    private String serviceName;
    private String environmentLabel;
    private String environmentSourceMessageId;
    private String contractingUnitId;
    private BigDecimal amount;
    private Instant addedAt;
    private Instant updatedAt;
    private Instant acceptanceRequiredSince;
    private String termsPresentationId;
    private String termsResource;
    private Instant acceptedAt;
}
