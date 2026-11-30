package br.com.urbana.connect.infrastructure.persistence.mongodb.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlertType;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Document(collection = "ai_funds_alerts")
public class AiFundsAlertDocument {
    @Id
    private String id;
    private AiFundsAlertType type;
    private long cycle;
    private BigDecimal remainingUsd;
    private BigDecimal monthlyUsageUsd;
    private Instant observedAt;
}
