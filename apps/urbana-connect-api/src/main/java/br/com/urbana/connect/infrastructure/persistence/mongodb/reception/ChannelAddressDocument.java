package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Opaque contact id to channel address. The address is only used by the
 * authorized operator transport; it is never exposed by the panel API.
 */
@Data
@Document(collection = "reception_channel_addresses")
public class ChannelAddressDocument {
    @Id
    private String contactId;
    private String address;
    private Instant updatedAt;
}
