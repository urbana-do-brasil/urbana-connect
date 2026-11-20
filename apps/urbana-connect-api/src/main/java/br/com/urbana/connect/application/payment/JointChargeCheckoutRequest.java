package br.com.urbana.connect.application.payment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** Explicit unit references; the server derives every scope and amount from evidence. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JointChargeCheckoutRequest(List<String> termsPresentationIds, String method) {
}
