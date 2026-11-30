package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

public final class MongoChannelAddressGateway implements ChannelAddressGateway {
    private final SpringDataChannelAddressRepository repository;
    private final Clock clock;

    public MongoChannelAddressGateway(SpringDataChannelAddressRepository repository) {
        this(repository, Clock.systemUTC());
    }

    public MongoChannelAddressGateway(SpringDataChannelAddressRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public void remember(String contactId, String normalizedAddress) {
        if (contactId == null || contactId.isBlank() || normalizedAddress == null || normalizedAddress.isBlank()) {
            throw new IllegalArgumentException("contactId and normalizedAddress are required");
        }
        ChannelAddressDocument document = new ChannelAddressDocument();
        document.setContactId(contactId);
        document.setAddress(normalizedAddress.trim());
        document.setUpdatedAt(Instant.now(clock));
        repository.save(document);
    }

    @Override
    public Optional<String> findAddress(String contactId) {
        return repository.findById(contactId).map(ChannelAddressDocument::getAddress);
    }
}
