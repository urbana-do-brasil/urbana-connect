package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoContractingOrderGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void roundTripsTheNumberedOrderAndItsRevisionHistory() {
        SpringDataContractingOrderRepository repository = mock(SpringDataContractingOrderRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", "unit-quarto", new BigDecimal("250.00"), NOW);

        ContractingOrder saved = new MongoContractingOrderGateway(repository, null).save(order);

        ArgumentCaptor<ContractingOrderDocument> document = ArgumentCaptor.forClass(
                ContractingOrderDocument.class);
        verify(repository).save(document.capture());
        assertThat(document.getValue().getConversationId()).isEqualTo("conversation-1");
        assertThat(document.getValue().getItems()).hasSize(2);
        assertThat(document.getValue().getHistory()).hasSize(2);
        assertThat(saved.summary()).contains("1. Decor Interiores — sala — R$ 400,00")
                .contains("2. Decor Pintura — quarto — R$ 250,00")
                .endsWith("Total: R$ 650,00");
        assertThat(saved.total()).isEqualByComparingTo("650.00");
        assertThat(saved.history()).extracting(revision -> revision.changeType())
                .containsExactly("ITEM_ADDED", "ITEM_ADDED");
    }

    @Test
    void readsTheOrderByConversation() {
        SpringDataContractingOrderRepository repository = mock(SpringDataContractingOrderRepository.class);
        ContractingOrderDocument document = new ContractingOrderDocument();
        document.setId("order-1");
        document.setConversationId("conversation-1");
        document.setContactId("contact-1");
        document.setRevision(0);
        document.setVersion(0);
        document.setCreatedAt(NOW);
        document.setUpdatedAt(NOW);
        when(repository.findFirstByConversationIdOrderByCreatedAtDescIdDesc("conversation-1"))
                .thenReturn(Optional.of(document));

        ContractingOrder order = new MongoContractingOrderGateway(repository, null)
                .findByConversationId("conversation-1").orElseThrow();

        var gateway = new MongoContractingOrderGateway(repository, null);
        when(repository.findFirstByContactIdOrderByCreatedAtDescIdDesc("contact-1"))
                .thenReturn(Optional.of(document));
        when(repository.findByConversationIdOrderByCreatedAtAscIdAsc("conversation-1"))
                .thenReturn(java.util.List.of(document));
        assertThat(gateway.findByContactId("contact-1")).contains(order);
        assertThat(gateway.findAllByConversationId("conversation-1")).containsExactly(order);
        assertThat(order.empty()).isTrue();
        assertThat(order.summary()).isEqualTo("Nenhum item no pedido. Total: R$ 0,00");
    }

    @Test
    void productionSaveUsesOneConditionalVersionUpdate() {
        SpringDataContractingOrderRepository repository = mock(SpringDataContractingOrderRepository.class);
        MongoTemplate template = mock(MongoTemplate.class);
        ContractingOrder order = ContractingOrder.open("order-1", "conversation-1", "contact-1", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", "unit-sala", new BigDecimal("400.00"), NOW);
        ContractingOrderDocument updated = new ContractingOrderDocument();
        updated.setId("order-1");
        updated.setConversationId("conversation-1");
        updated.setContactId("contact-1");
        updated.setRevision(1);
        updated.setVersion(1);
        updated.setCreatedAt(NOW);
        updated.setUpdatedAt(NOW);
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(ContractingOrderDocument.class)))
                .thenReturn(updated);

        ContractingOrder saved = new MongoContractingOrderGateway(repository, template)
                .saveExpected(order, 0);

        assertThat(saved.version()).isEqualTo(1);
        verify(template).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(ContractingOrderDocument.class));
    }
}
