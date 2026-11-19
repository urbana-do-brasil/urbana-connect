package br.com.urbana.connect.application.operator;

/** Internal e-mail transport used for internal operational notices only. */
public interface OperatorEmailGateway {
    void send(OperatorEmail email);
}
