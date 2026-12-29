package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperation;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperationState;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OperatorConversationMessagingServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final OperatorIdentity.Principal ACTOR_A =
            new OperatorIdentity.Principal("operator-a", "Atendente A", "a@example.test", "ATTENDANT");
    private static final OperatorIdentity.Principal ACTOR_B =
            new OperatorIdentity.Principal("operator-b", "Atendente B", "b@example.test", "ATTENDANT");

    @Test
    void validatesIdempotencyKeysByCodePointAndUsefulTextByUnicodeWhitespace() {
        assertThat(OperatorConversationMessagingService.normalizeIdempotencyKey(null)).isNull();
        assertThat(OperatorConversationMessagingService.normalizeIdempotencyKey("   ")).isNull();
        assertThat(OperatorConversationMessagingService.normalizeIdempotencyKey("  chave-1  ")).isEqualTo("chave-1");
        assertThat(OperatorConversationMessagingService.normalizeIdempotencyKey("\uD83D\uDE00".repeat(128))).hasSize(256);
        assertThat(OperatorConversationMessagingService.normalizeIdempotencyKey("\uD83D\uDE00".repeat(129))).isNull();

        assertThat(OperatorConversationMessagingService.isValidUsefulText(null)).isFalse();
        assertThat(OperatorConversationMessagingService.isValidUsefulText(" \u00a0\n\t ")).isFalse();
        assertThat(OperatorConversationMessagingService.isValidUsefulText("  Oi  ")).isTrue();
        assertThat(OperatorConversationMessagingService.isValidUsefulText("\uD83D\uDE00".repeat(8000))).isTrue();
        assertThat(OperatorConversationMessagingService.isValidUsefulText("\uD83D\uDE00".repeat(8001))).isFalse();
    }

    @Test
    void rejectsInvalidActorKeyAndTextBeforeTouchingStorage() {
        OperatorConversationMessagingService service = service(
                mock(ReceptionConversationGateway.class), mock(ReceptionTranscriptGateway.class),
                mock(ChannelAddressGateway.class), mock(WhatsAppMessageGateway.class),
                mock(OperatorMessageOperationGateway.class), mock(HumanAttendanceGateway.class));

        assertThatThrownBy(() -> service.send("contact-1", "key", "Oi",
                new OperatorIdentity.Principal(" ", "Sem id", "x@example.test", "ATTENDANT")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.send("contact-1", " ", "Oi", ACTOR_A))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.send("contact-1", "key", " \n ", ACTOR_A))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reconcile("contact-1", null,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void returnsThePendingMessageWhenOneUnresolvedOperationBlocksANewSend() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        OperatorMessageOperationGateway operations = mock(OperatorMessageOperationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        ReceptionConversation conversation = humanConversation("conv-1", "contact-1", 1);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(conversation));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR_A.id(), NOW)));
        OperatorMessageOperation pending = OperatorMessageOperation.reserved("pending-key", ACTOR_A.id(),
                "contact-1", "conv-1", OperatorConversationMessagingService.ACTION_SEND, "digest",
                "Mensagem pendente", "event-pending", NOW);
        when(operations.findOpenByConversationId("conv-1")).thenReturn(List.of(pending));
        OperatorConversationMessagingService service = service(
                conversations, transcript, addresses, whatsapp, operations, attendance);

        assertThatThrownBy(() -> service.send("contact-1", "new-key", "Outra mensagem", ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.MESSAGE_PENDING);
                    assertThat(failure.pending()).isNotNull();
                    assertThat(failure.pending().idempotencyKey()).isEqualTo("pending-key");
                    assertThat(failure.pending().text()).isEqualTo("Mensagem pendente");
                });
    }

    @Test
    void rejectsReconciliationByAnotherOperatorAndUnknownOperations() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        OperatorMessageOperationGateway operations = mock(OperatorMessageOperationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        ReceptionConversation conversation = humanConversation("conv-1", "contact-1", 1);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(conversation));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR_B.id(), NOW)));
        OperatorConversationMessagingService service = service(
                conversations, transcript, addresses, whatsapp, operations, attendance);

        when(operations.findByIdempotencyKey("missing-key")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.reconcile("contact-1", "missing-key",
                OperatorConversationMessagingService.ReconciliationOutcome.FAILED, ACTOR_B))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.MESSAGE_NOT_FOUND));

        OperatorMessageOperation fromA = OperatorMessageOperation.reserved("key-a", ACTOR_A.id(),
                "contact-1", "conv-1", OperatorConversationMessagingService.ACTION_SEND, "digest",
                "Mensagem", "event-a", NOW);
        when(operations.findByIdempotencyKey("key-a")).thenReturn(Optional.of(fromA));
        assertThatThrownBy(() -> service.reconcile("contact-1", "key-a",
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_B))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.IDEMPOTENCY_CONFLICT));
    }

    @Test
    void replaysSentOperationAndRejectsAnotherAuthorsKey() throws Exception {
        Fixture fixture = fixture();
        String key = "sent-key";
        String text = "Mensagem enviada";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        OperatorMessageOperation sent = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.SENT);
        when(fixture.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(sent));
        when(fixture.transcript.findByEventId(eventId)).thenReturn(Optional.of(
                message(eventId, "conv-1", text)));

        var receipt = fixture.service.send("contact-1", key, text, ACTOR_A);

        assertThat(receipt.status()).isEqualTo("SENT");
        assertThat(receipt.duplicate()).isTrue();

        when(fixture.operations.findByIdempotencyKey("other-key"))
                .thenReturn(Optional.of(operation("other-key", ACTOR_B.id(), text,
                        ReceptionEventIds.outbound("operator-message:other-key", "conv-1"),
                        OperatorMessageOperationState.RESERVED)));
        assertThatThrownBy(() -> fixture.service.send("contact-1", "other-key", text, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.IDEMPOTENCY_CONFLICT));
    }

    @Test
    void enforcesTheRealTwentyFourHourWindowWithTheControlledClock() throws Exception {
        Fixture closed = fixture();
        when(closed.transcript.findByConversationId("conv-1")).thenReturn(List.of(
                inboundAt(NOW.minus(Duration.ofHours(24)))));
        assertThatThrownBy(() -> closed.service.send("contact-1", "closed-key", "Mensagem", ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.WINDOW_CLOSED));
        verify(closed.operations, never()).insertIfAbsent(any());
        verify(closed.transcript, never()).appendIfAbsent(any());
        verifyNoInteractions(closed.whatsapp);

        Fixture open = fixture();
        when(open.transcript.findByConversationId("conv-1")).thenReturn(List.of(
                inboundAt(NOW.minus(Duration.ofHours(24)).plusSeconds(1))));
        String key = "open-key";
        String text = "Mensagem";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        when(open.operations.insertIfAbsent(any())).thenReturn(true);
        when(open.operations.transition(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(operation(key, ACTOR_A.id(), text, eventId,
                        OperatorMessageOperationState.SENT)));
        when(open.transcript.appendIfAbsent(any())).thenReturn(true);
        when(open.transcript.findByEventId(eventId)).thenReturn(Optional.empty());

        var receipt = open.service.send("contact-1", key, text, ACTOR_A);

        assertThat(receipt.status()).isEqualTo("SENT");
        verify(open.whatsapp).sendTextMessage("5500000000101", text);
    }

    @Test
    void sendReturnsDuplicateWhenCanonicalHistoryAlreadyExistsAfterReservation() throws Exception {
        Fixture fixture = fixture();
        String key = "prior-key";
        String text = "Mensagem anterior";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        when(fixture.operations.insertIfAbsent(any())).thenReturn(true);
        when(fixture.transcript.findByEventId(eventId)).thenReturn(Optional.of(
                message(eventId, "conv-1", text)));

        var receipt = fixture.service.send("contact-1", key, text, ACTOR_A);

        assertThat(receipt.status()).isEqualTo("SENT");
        assertThat(receipt.duplicate()).isTrue();
    }

    @Test
    void sendReplaysTheWinnerWhenTheReservationLosesTheInsertRace() throws Exception {
        Fixture fixture = fixture();
        String key = "raced-key";
        String text = "Mensagem concorrente";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        OperatorMessageOperation winner = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.SENT);
        when(fixture.operations.insertIfAbsent(any())).thenReturn(false);
        when(fixture.operations.findByIdempotencyKey(key)).thenReturn(Optional.empty(), Optional.of(winner));
        when(fixture.transcript.findByEventId(eventId)).thenReturn(Optional.of(
                message(eventId, "conv-1", text)));

        var receipt = fixture.service.send("contact-1", key, text, ACTOR_A);

        assertThat(receipt.status()).isEqualTo("SENT");
        assertThat(receipt.duplicate()).isTrue();
    }

    @Test
    void sendReturnsPendingWhenTheSendingTransitionLosesARace() throws Exception {
        Fixture fixture = fixture();
        String key = "transition-key";
        String text = "Mensagem em transição";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        OperatorMessageOperation winner = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.SENT);
        when(fixture.operations.insertIfAbsent(any())).thenReturn(true);
        when(fixture.operations.transition(eq(key), eq(Set.of(OperatorMessageOperationState.RESERVED)),
                eq(OperatorMessageOperationState.SENDING), any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        when(fixture.operations.findByIdempotencyKey(key)).thenReturn(Optional.empty(), Optional.of(winner));
        when(fixture.transcript.findByEventId(eventId)).thenReturn(Optional.empty(), Optional.of(
                message(eventId, "conv-1", text)));

        var receipt = fixture.service.send("contact-1", key, text, ACTOR_A);

        assertThat(receipt.status()).isEqualTo("SENT");
        assertThat(receipt.duplicate()).isTrue();
    }

    @Test
    void sendRecordsPendingAndHistoryFailuresWithoutCallingTheChannel() throws Exception {
        Fixture fixture = fixture();
        String historyKey = "history-key";
        String historyText = "Mensagem sem histórico";
        String historyEventId = ReceptionEventIds.outbound("operator-message:" + historyKey, "conv-1");
        when(fixture.operations.insertIfAbsent(any())).thenReturn(true);
        when(fixture.operations.transition(eq(historyKey), eq(Set.of(OperatorMessageOperationState.RESERVED)),
                eq(OperatorMessageOperationState.SENDING), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(operation(historyKey, ACTOR_A.id(), historyText, historyEventId,
                        OperatorMessageOperationState.SENDING)));
        when(fixture.transcript.findByEventId(historyEventId)).thenReturn(Optional.empty());
        when(fixture.transcript.appendIfAbsent(any())).thenThrow(new IllegalStateException("history down"));
        assertThatThrownBy(() -> fixture.service.send("contact-1", historyKey, historyText, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.SEND_PENDING));

        Fixture second = fixture();
        String unconfirmedKey = "unconfirmed-key";
        String unconfirmedText = "Mensagem não confirmada";
        String unconfirmedEventId = ReceptionEventIds.outbound("operator-message:" + unconfirmedKey, "conv-1");
        when(second.operations.insertIfAbsent(any())).thenReturn(true);
        when(second.operations.transition(eq(unconfirmedKey), eq(Set.of(OperatorMessageOperationState.RESERVED)),
                eq(OperatorMessageOperationState.SENDING), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(operation(unconfirmedKey, ACTOR_A.id(), unconfirmedText,
                        unconfirmedEventId, OperatorMessageOperationState.SENDING)));
        when(second.transcript.findByEventId(unconfirmedEventId))
                .thenReturn(Optional.empty()).thenThrow(new IllegalStateException("read down"));
        when(second.transcript.appendIfAbsent(any())).thenReturn(true);
        assertThatThrownBy(() -> second.service.send("contact-1", unconfirmedKey, unconfirmedText, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.SEND_PENDING));
    }

    @Test
    void reconcileReplaysResolvedStatesAndRejectsOppositeOutcomes() throws Exception {
        Fixture fixture = fixture();
        String sentKey = "reconcile-sent";
        String text = "Mensagem conciliada";
        String sentEventId = ReceptionEventIds.outbound("operator-message:" + sentKey, "conv-1");
        when(fixture.operations.findByIdempotencyKey(sentKey)).thenReturn(Optional.of(
                operation(sentKey, ACTOR_A.id(), text, sentEventId, OperatorMessageOperationState.SENT)));
        when(fixture.transcript.findByEventId(sentEventId)).thenReturn(Optional.of(
                message(sentEventId, "conv-1", text)));
        var duplicate = fixture.service.reconcile("contact-1", sentKey,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A);
        assertThat(duplicate.duplicate()).isTrue();
        assertThatThrownBy(() -> fixture.service.reconcile("contact-1", sentKey,
                OperatorConversationMessagingService.ReconciliationOutcome.FAILED, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.ALREADY_RESOLVED));

        String failedKey = "reconcile-failed";
        String failedEventId = ReceptionEventIds.outbound("operator-message:" + failedKey, "conv-1");
        when(fixture.operations.findByIdempotencyKey(failedKey)).thenReturn(Optional.of(
                operation(failedKey, ACTOR_A.id(), text, failedEventId, OperatorMessageOperationState.FAILED)));
        var failed = fixture.service.reconcile("contact-1", failedKey,
                OperatorConversationMessagingService.ReconciliationOutcome.FAILED, ACTOR_A);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.duplicate()).isTrue();
        assertThatThrownBy(() -> fixture.service.reconcile("contact-1", failedKey,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.ALREADY_RESOLVED));
    }

    @Test
    void reconcileHandlesHistoryFailuresConcurrentResolutionAndCanonicalEvidence() throws Exception {
        Fixture fixture = fixture();
        String key = "reconcile-open";
        String text = "Mensagem aberta";
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, "conv-1");
        OperatorMessageOperation open = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.PENDING);
        when(fixture.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(open));
        when(fixture.transcript.appendIfAbsent(any())).thenThrow(new IllegalStateException("down"));
        assertThatThrownBy(() -> fixture.service.reconcile("contact-1", key,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.SEND_PENDING));

        Fixture readFailure = fixture();
        when(readFailure.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(open));
        when(readFailure.transcript.appendIfAbsent(any())).thenReturn(true);
        when(readFailure.transcript.findByEventId(eventId)).thenThrow(new IllegalStateException("read down"));
        assertThatThrownBy(() -> readFailure.service.reconcile("contact-1", key,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.SEND_PENDING));

        Fixture canonicalFailure = fixture();
        when(canonicalFailure.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(open));
        when(canonicalFailure.transcript.findByEventId(eventId)).thenReturn(Optional.of(
                message(eventId, "conv-1", text)));
        when(canonicalFailure.operations.transition(eq(key), eq(Set.of(
                        OperatorMessageOperationState.RESERVED, OperatorMessageOperationState.SENDING,
                        OperatorMessageOperationState.PENDING)),
                eq(OperatorMessageOperationState.SENT), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(open));
        assertThatThrownBy(() -> canonicalFailure.service.reconcile("contact-1", key,
                OperatorConversationMessagingService.ReconciliationOutcome.FAILED, ACTOR_A))
                .isInstanceOfSatisfying(OperatorMessagingException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorMessagingException.Code.ALREADY_RESOLVED));

        Fixture concurrent = fixture();
        OperatorMessageOperation sent = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.SENT);
        when(concurrent.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(open), Optional.of(sent));
        when(concurrent.transcript.appendIfAbsent(any())).thenReturn(true);
        when(concurrent.transcript.findByEventId(eventId)).thenReturn(Optional.of(
                message(eventId, "conv-1", text)));
        when(concurrent.operations.transition(eq(key), eq(Set.of(
                        OperatorMessageOperationState.RESERVED, OperatorMessageOperationState.SENDING,
                        OperatorMessageOperationState.PENDING)),
                eq(OperatorMessageOperationState.SENT), any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        var duplicate = concurrent.service.reconcile("contact-1", key,
                OperatorConversationMessagingService.ReconciliationOutcome.SENT, ACTOR_A);
        assertThat(duplicate.status()).isEqualTo("SENT");
        assertThat(duplicate.duplicate()).isTrue();

        Fixture failedRace = fixture();
        OperatorMessageOperation failed = operation(key, ACTOR_A.id(), text, eventId,
                OperatorMessageOperationState.FAILED);
        when(failedRace.operations.findByIdempotencyKey(key)).thenReturn(Optional.of(open), Optional.of(failed));
        when(failedRace.transcript.findByEventId(eventId)).thenReturn(Optional.empty());
        when(failedRace.operations.transition(eq(key), eq(Set.of(
                        OperatorMessageOperationState.RESERVED, OperatorMessageOperationState.SENDING,
                        OperatorMessageOperationState.PENDING)),
                eq(OperatorMessageOperationState.FAILED), any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        var failedDuplicate = failedRace.service.reconcile("contact-1", key,
                OperatorConversationMessagingService.ReconciliationOutcome.FAILED, ACTOR_A);
        assertThat(failedDuplicate.status()).isEqualTo("FAILED");
        assertThat(failedDuplicate.duplicate()).isTrue();
    }

    private static OperatorConversationMessagingService service(
            ReceptionConversationGateway conversations, ReceptionTranscriptGateway transcript,
            ChannelAddressGateway addresses, WhatsAppMessageGateway whatsapp,
            OperatorMessageOperationGateway operations, HumanAttendanceGateway attendance) {
        OperatorConversationLock lock = new OperatorConversationLock() {
            @Override
            public <T> T withLock(String conversationId, Supplier<T> action) {
                return action.get();
            }
        };
        return new OperatorConversationMessagingService(conversations, transcript, addresses, whatsapp,
                operations, new OperatorConversationMutationGuard(lock, attendance),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ReceptionConversation humanConversation(String id, String contactId, long version) {
        return new ReceptionConversation(id, contactId, ReceptionMode.HUMAN, CommercialStage.ICP,
                "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED, "handoff",
                NOW, NOW, version);
    }

    private static OperatorMessageOperation operation(String key, String actorId, String text,
                                                      String eventId, OperatorMessageOperationState state) {
        return new OperatorMessageOperation(key, actorId, "contact-1", "conv-1",
                OperatorConversationMessagingService.ACTION_SEND, digest(text), text, eventId,
                state, null, NOW, NOW, null, null, null);
    }

    private static ReceptionMessage message(String eventId, String conversationId, String text) {
        return new ReceptionMessage("message-" + eventId, eventId, "correlation-1", conversationId,
                "contact-1", ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT, text, null, null, NOW);
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Fixture fixture() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        OperatorMessageOperationGateway operations = mock(OperatorMessageOperationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversation("conv-1", "contact-1", 1)));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR_A.id(), NOW)));
        when(addresses.findAddress("contact-1")).thenReturn(Optional.of("5500000000101"));
        when(transcript.findByConversationId("conv-1")).thenReturn(List.of(inboundAt(NOW.minusSeconds(60))));
        when(operations.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(operations.findOpenByConversationId("conv-1")).thenReturn(List.of());
        OperatorConversationMessagingService service = service(
                conversations, transcript, addresses, whatsapp, operations, attendance);
        return new Fixture(service, transcript, operations, whatsapp);
    }

    private static ReceptionMessage inboundAt(Instant at) {
        return new ReceptionMessage("inbound-1", "event-inbound", "correlation-1", "conv-1", "contact-1",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "Oi", null, null, at);
    }

    private record Fixture(OperatorConversationMessagingService service,
                           ReceptionTranscriptGateway transcript,
                           OperatorMessageOperationGateway operations,
                           WhatsAppMessageGateway whatsapp) { }
}
