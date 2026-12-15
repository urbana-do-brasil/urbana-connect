package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MongoHandoffConfirmationGatewayTest {
    private final SpringDataHandoffConfirmationRepository repository =
            mock(SpringDataHandoffConfirmationRepository.class);
    private final MongoHandoffConfirmationGateway gateway = new MongoHandoffConfirmationGateway(repository);
    private final Instant now = Instant.parse("2026-12-14T10:00:00Z");
    private final HandoffConfirmation pending = HandoffConfirmation.pending(
            "ack", "handoff", "conversation", "contact", "Mensagem", now);

    @Test
    void preservesDeliveryHistoryAndNeverOverwritesSentStateOnRepeatedCreation() {
        when(repository.insert(any(HandoffConfirmationDocument.class))).thenAnswer(call -> call.getArgument(0));
        when(repository.save(any(HandoffConfirmationDocument.class))).thenAnswer(call -> {
            HandoffConfirmationDocument stored = call.getArgument(0);
            when(repository.findById(stored.getId())).thenReturn(Optional.of(stored));
            return stored;
        });

        assertThat(gateway.createIfAbsent(pending)).isEqualTo(pending);
        HandoffConfirmation failed = pending.attemptFailed(now.plusSeconds(1));
        assertThat(gateway.save(failed)).isEqualTo(failed);
        HandoffConfirmation sent = failed.sent(now.plusSeconds(2));
        assertThat(gateway.save(sent)).isEqualTo(sent);
        assertThat(gateway.createIfAbsent(pending)).isEqualTo(sent);
        verify(repository).insert(any(HandoffConfirmationDocument.class));
    }

    @Test
    void readsWinnerWhenAnotherWriterInsertsFirst() {
        when(repository.insert(any(HandoffConfirmationDocument.class))).thenAnswer(call -> {
            HandoffConfirmationDocument winner = call.getArgument(0);
            winner.setAttempts(1);
            winner.setSentAt(now);
            winner.setLastAttemptAt(now);
            when(repository.findById(winner.getId())).thenReturn(Optional.of(winner));
            throw new DuplicateKeyException("concurrent insert");
        });

        assertThat(gateway.createIfAbsent(pending)).isEqualTo(pending.sent(now));
        verify(repository, never()).save(any(HandoffConfirmationDocument.class));
    }

    @Test
    void propagatesConflictWhenTheConfirmationCannotBeFound() {
        DuplicateKeyException conflict = new DuplicateKeyException("unexpected conflict");
        when(repository.insert(any(HandoffConfirmationDocument.class))).thenThrow(conflict);
        assertThatThrownBy(() -> gateway.createIfAbsent(pending)).isSameAs(conflict);
    }
}
