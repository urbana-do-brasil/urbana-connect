package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoHandoffConfirmationGatewayTest {
    private final SpringDataHandoffConfirmationRepository repository =
            mock(SpringDataHandoffConfirmationRepository.class);
    private final MongoTemplate template = mock(MongoTemplate.class);
    private final MongoHandoffConfirmationGateway gateway =
            new MongoHandoffConfirmationGateway(repository, template);
    private final Instant now = Instant.parse("2026-12-14T10:00:00Z");
    private final HandoffConfirmation pending = HandoffConfirmation.pending(
            "ack", "handoff", "conversation", "contact", "Mensagem", now);

    @Test
    void preservesDeliveryHistoryAndNeverOverwritesSentStateOnRepeatedCreation() {
        when(repository.insert(any(HandoffConfirmationDocument.class))).thenAnswer(call -> call.getArgument(0));
        HandoffConfirmation sent = pending.sent(now.plusSeconds(2));
        HandoffConfirmationDocument stored = document(sent);
        when(repository.findById("ack")).thenReturn(Optional.of(stored));

        assertThat(gateway.createIfAbsent(pending)).isEqualTo(sent);
        verify(repository).findById("ack");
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

    @Test
    void claimsOnlyThroughTheAtomicConditionalUpdate() {
        HandoffConfirmation claimed = pending.claim(now.plusSeconds(1));
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(HandoffConfirmationDocument.class)))
                .thenReturn(document(claimed));

        assertThat(gateway.claimIfPending("ack", now.plusSeconds(1))).contains(claimed);
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(HandoffConfirmationDocument.class)))
                .thenReturn(null);
        assertThat(gateway.claimIfPending("ack", now.plusSeconds(2))).isEmpty();
    }

    @Test
    void recordsSentAndFailedAttemptsWithConditionalUpdates() {
        HandoffConfirmation sent = pending.sent(now.plusSeconds(2));
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(HandoffConfirmationDocument.class)))
                .thenReturn(document(sent));
        assertThat(gateway.markSentIfClaimed("ack", now.plusSeconds(2))).contains(sent);

        HandoffConfirmation failed = pending.attemptFailed(now.plusSeconds(3));
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(HandoffConfirmationDocument.class)))
                .thenReturn(document(failed));
        assertThat(gateway.markAttemptFailedIfClaimed("ack", now.plusSeconds(3))).contains(failed);
    }

    @Test
    void markSentFallsBackToAnAlreadyDeliveredDocumentOrEmptyWhenTheClaimIsGone() {
        HandoffConfirmation sent = pending.sent(now.plusSeconds(2));
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(HandoffConfirmationDocument.class)))
                .thenReturn(null);
        when(repository.findById("ack")).thenReturn(Optional.of(document(sent)));
        assertThat(gateway.markSentIfClaimed("ack", now.plusSeconds(2))).contains(sent);

        when(repository.findById("ack")).thenReturn(Optional.of(document(pending)));
        assertThat(gateway.markSentIfClaimed("ack", now.plusSeconds(3))).isEmpty();
    }

    private HandoffConfirmationDocument document(HandoffConfirmation value) {
        HandoffConfirmationDocument document = new HandoffConfirmationDocument();
        document.setId(value.id());
        document.setHandoffId(value.handoffId());
        document.setConversationId(value.conversationId());
        document.setContactId(value.contactId());
        document.setText(value.text());
        document.setCreatedAt(value.createdAt());
        document.setUpdatedAt(value.updatedAt());
        document.setSentAt(value.sentAt());
        document.setAttempts(value.attempts());
        document.setLastAttemptAt(value.lastAttemptAt());
        document.setClaimedAt(value.claimedAt());
        return document;
    }
}
