package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "payment_fiscal_profiles")
public class FiscalProfileDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String conversationId;
    private String contactId;
    private FiscalPersonType personType;
    private String name;
    @Indexed
    private String taxId;
    private String email;
    private String phone;
    private String postalCode;
    private String street;
    private String number;
    private String complement;
    private String district;
    private String city;
    private String state;
    private String country;
    @Indexed(sparse = true)
    private String asaasCustomerId;
    private Instant createdAt;
    private boolean reviewPending;
    private Instant reviewedAt;
    private Instant updatedAt;
}
