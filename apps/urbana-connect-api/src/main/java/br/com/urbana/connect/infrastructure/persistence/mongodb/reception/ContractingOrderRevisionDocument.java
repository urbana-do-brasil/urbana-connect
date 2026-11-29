package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

@Data
public class ContractingOrderRevisionDocument {
    private long revision;
    private String changeType;
    private String summary;
    private BigDecimal total;
    private Instant recordedAt;
}
