package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.ContractingOrder;

import java.util.List;
import java.util.Optional;

/** Durable orders owned by one conversation; the latest one is the current order. */
public interface ContractingOrderGateway {
    Optional<ContractingOrder> findById(String id);

    Optional<ContractingOrder> findByConversationId(String conversationId);

    Optional<ContractingOrder> findByContactId(String contactId);

    /** Every purchase of the conversation, oldest first, including paid orders. */
    List<ContractingOrder> findAllByConversationId(String conversationId);

    /** Resolves the order that owns an item, including orders already paid. */
    Optional<ContractingOrder> findByContractingUnitId(String contractingUnitId);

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
