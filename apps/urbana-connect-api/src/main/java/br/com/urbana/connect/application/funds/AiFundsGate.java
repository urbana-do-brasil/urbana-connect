package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;

import java.util.Objects;

/**
 * Authoritative gate for paid inference. With no durable observation it keeps
 * the previous baseline (allowed); once exhaustion is observed it blocks until
 * a later observation shows purchased credits again.
 */
public final class AiFundsGate {
    private final AiFundsStateGateway states;

    public AiFundsGate(AiFundsStateGateway states) {
        this.states = Objects.requireNonNull(states, "states");
    }

    public boolean paidInferenceAllowed() {
        return states.find().map(state -> !state.isExhausted()).orElse(true);
    }
}
