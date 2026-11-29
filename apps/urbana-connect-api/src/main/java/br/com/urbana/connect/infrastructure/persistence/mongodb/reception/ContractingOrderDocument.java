package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Data
@Document(collection = "reception_contracting_orders")
public class ContractingOrderDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String conversationId;
    @Indexed
    private String contactId;
    private List<ContractingOrderItemDocument> items = new ArrayList<>();
    private long revision;
    private long version;
    private List<ContractingOrderRevisionDocument> history = new ArrayList<>();
    private Instant createdAt;
    private Instant updatedAt;
}
