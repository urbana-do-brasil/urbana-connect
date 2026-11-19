package br.com.urbana.connect.domain.funds.port.out;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;

/** Durable outbox claim used to keep each cycle notice idempotent across restarts. */
public interface AiFundsAlertStore {
    boolean insertIfAbsent(AiFundsAlert alert);
}
