package br.com.urbana.connect.domain.reception.port.out;

import java.util.Optional;

/** Resolves the channel address that originated an opaque reception contact. */
public interface ChannelAddressGateway {
    void remember(String contactId, String normalizedAddress);

    Optional<String> findAddress(String contactId);
}
