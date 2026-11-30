package br.com.urbana.connect.application.funds;

import java.math.BigDecimal;
import java.time.Instant;

/** Safe, non-PII projection for operations and tests. */
public record AiFundsStatus(BigDecimal remainingUsd,
                            BigDecimal monthlyUsageUsd,
                            String usageMonth,
                            boolean exhausted,
                            boolean lowAlertSent,
                            boolean exhaustedAlertSent,
                            long cycle,
                            Instant observedAt) {
}
