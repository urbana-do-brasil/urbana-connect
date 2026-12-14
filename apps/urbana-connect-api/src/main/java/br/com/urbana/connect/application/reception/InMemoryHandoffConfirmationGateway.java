package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Isolated-test fallback; production wiring uses the Mongo gateway. */
public final class InMemoryHandoffConfirmationGateway implements HandoffConfirmationGateway {
    private final ConcurrentMap<String, HandoffConfirmation> values = new ConcurrentHashMap<>();

    @Override
    public Optional<HandoffConfirmation> findById(String id) {
        return Optional.ofNullable(values.get(id));
    }

    @Override
    public HandoffConfirmation createIfAbsent(HandoffConfirmation confirmation) {
        return values.computeIfAbsent(confirmation.id(), ignored -> confirmation);
    }

    @Override
    public HandoffConfirmation save(HandoffConfirmation confirmation) {
        values.put(confirmation.id(), confirmation);
        return confirmation;
    }
}
