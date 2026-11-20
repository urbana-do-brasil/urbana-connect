package br.com.urbana.connect.domain.notice.port.out;

import br.com.urbana.connect.domain.notice.model.NoticePreference;

import java.time.Instant;
import java.util.Optional;

/** Durable unit-scoped notice permission and evidence. */
public interface NoticePreferenceGateway {
    Optional<NoticePreference> find(String contactId, String contractingUnitId);

    NoticePreference offerIfAbsent(NoticePreference offer);

    Optional<NoticePreference> applyChoice(String id, long expectedVersion,
                                           NoticePreference decision, Instant now);
}
