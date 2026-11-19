package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoChannelAddressGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void remembersAndResolvesTheChannelAddressForAnOpaqueContact() {
        SpringDataChannelAddressRepository repository = mock(SpringDataChannelAddressRepository.class);
        ChannelAddressDocument document = new ChannelAddressDocument();
        document.setContactId("wa:abc");
        document.setAddress("5511999999999");
        document.setUpdatedAt(NOW);
        when(repository.findById("wa:abc")).thenReturn(Optional.of(document));
        when(repository.save(any(ChannelAddressDocument.class))).thenAnswer(invocation -> invocation.getArgument(0));
        MongoChannelAddressGateway gateway = new MongoChannelAddressGateway(repository);

        gateway.remember("wa:abc", "5511999999999");

        assertThat(gateway.findAddress("wa:abc")).contains("5511999999999");
        verify(repository).save(any(ChannelAddressDocument.class));
    }
}
