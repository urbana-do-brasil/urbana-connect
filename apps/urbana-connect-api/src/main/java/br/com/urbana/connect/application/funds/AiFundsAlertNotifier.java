package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;

/** Internal-only notifier; a false result means the durable claim already existed. */
public interface AiFundsAlertNotifier {
    boolean notifyIfAbsent(AiFundsAlert alert);
}
