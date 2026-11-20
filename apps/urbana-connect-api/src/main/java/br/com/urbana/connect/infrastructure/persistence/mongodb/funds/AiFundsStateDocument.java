package br.com.urbana.connect.infrastructure.persistence.mongodb.funds;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Document(collection = "ai_funds_state")
public class AiFundsStateDocument {
    @Id
    private String id;
    private long cycle;
    private BigDecimal remainingUsd;
    private BigDecimal totalCreditsUsd;
    private BigDecimal totalUsageUsd;
    private String usageMonth;
    private BigDecimal monthUsageBaselineUsd;
    private BigDecimal monthlyUsageUsd;
    private boolean lowAlertSent;
    private boolean exhaustedAlertSent;
    private Instant observedAt;
    private long version;
}
