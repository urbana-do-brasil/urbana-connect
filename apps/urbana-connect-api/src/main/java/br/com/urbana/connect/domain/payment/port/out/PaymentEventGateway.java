package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;

public interface PaymentEventGateway {
    /** Persists the provider event id before business rules; false means a redelivery. */
    boolean recordIfAbsent(PaymentEventRecord event);
}
