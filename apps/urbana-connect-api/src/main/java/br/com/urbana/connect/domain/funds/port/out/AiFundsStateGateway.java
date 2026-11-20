package br.com.urbana.connect.domain.funds.port.out;

import br.com.urbana.connect.domain.funds.model.AiFundsState;

import java.util.Optional;

public interface AiFundsStateGateway {
    Optional<AiFundsState> find();

    AiFundsState save(AiFundsState state);
}
