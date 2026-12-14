package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;

import java.util.Optional;

/** Durable delivery state for the single customer-facing handoff confirmation. */
public interface HandoffConfirmationGateway {
    Optional<HandoffConfirmation> findById(String id);

    HandoffConfirmation createIfAbsent(HandoffConfirmation confirmation);

    HandoffConfirmation save(HandoffConfirmation confirmation);
}
