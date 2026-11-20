package br.com.urbana.connect.domain.funds.port.out;

import br.com.urbana.connect.domain.funds.model.AiFundsBalance;

/** Read-only provider boundary. Implementations must never purchase or recharge credits. */
public interface AiFundsBalanceGateway {
    AiFundsBalance fetch();
}
