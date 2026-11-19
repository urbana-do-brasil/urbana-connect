package br.com.urbana.connect.application.funds;

/** Internal e-mail transport. It must never be used for customer communication. */
public interface AiFundsAlertEmailGateway {
    void send(AiFundsAlertEmail email);
}
