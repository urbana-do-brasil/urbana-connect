package br.com.urbana.connect.application.payment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** Minimal Asaas payment event contract; unknown provider fields stay ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AsaasWebhookEvent(String id, String event, Payment payment) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Payment(String id, String customer, BigDecimal value, String billingType, String status,
                          String externalReference, Boolean deleted) {
    }
}
