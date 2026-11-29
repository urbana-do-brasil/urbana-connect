package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.ContractingOrder;

import java.util.Optional;

/** Durable open order owned by one conversation. */
public interface ContractingOrderGateway {
    Optional<ContractingOrder> findById(String id);

    Optional<ContractingOrder> findByConversationId(String conversationId);

    Optional<ContractingOrder> findByContactId(String contactId);

    ContractingOrder save(ContractingOrder order);

    /**
     * Persists a business or acceptance transition only when nobody else
     * changed the order version read by the caller.
     */
    default ContractingOrder saveExpected(ContractingOrder order, long expectedVersion) {
        if (order.version() != expectedVersion + 1) {
            throw new IllegalArgumentException("order version does not follow expected version");
        }
        return save(order);
    }
}
