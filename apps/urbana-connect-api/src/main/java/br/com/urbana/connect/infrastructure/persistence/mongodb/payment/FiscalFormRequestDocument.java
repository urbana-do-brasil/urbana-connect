package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "fiscal_form_requests")
public class FiscalFormRequestDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String tokenHash;
    private String contactId;
    private String conversationId;
    private Instant expiresAt;
    private Instant usedAt;
    private Instant createdAt;
    private Long orderRevision;
    private String orderId;
    private PaymentMethod paymentMethod;
}
