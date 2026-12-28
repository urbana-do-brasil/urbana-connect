package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.servicecatalog.model.ServiceCatalogItem;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class OperatorPanelServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void listsOnlyHumanOwnedConversationsWithOperationalContext() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation waiting = human("conversation-human", "poc:bia", "dúvida técnica", NOW);
        conversations.save(waiting);
        conversations.save(ReceptionConversation.start("conversation-ai", "poc:ana", NOW));
        MemoryAttendance attendance = new MemoryAttendance();
        OperatorPanelService service = service(conversations, new MemoryTranscript(), attendance,
                new MemoryAddresses(), new RecordingWhatsApp(), mock(ReceptionOrchestrator.class));

        OperatorPanelService.QueueSnapshot queue = service.queue();

        assertThat(queue.conversations()).singleElement().satisfies(item -> {
            assertThat(item.contactId()).isEqualTo("poc:bia");
            assertThat(item.status()).isEqualTo("WAITING");
            assertThat(item.reason()).isEqualTo("dúvida técnica");
            assertThat(item.serviceType()).isEqualTo("DECOR_INTERIORES");
            assertThat(item.commercialStage()).isEqualTo("ICP");
        });
        assertThat(queue.waitingCount()).isEqualTo(1);
    }

    @Test
    void readsHistoryOnlyForHumanOwnedConversations() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "poc:bia", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(message(human, "event-1", ReceptionMessageSender.CONTACT, "Preciso de ajuda"));
        OperatorPanelService service = service(conversations, transcript, new MemoryAttendance(),
                new MemoryAddresses(), new RecordingWhatsApp(), mock(ReceptionOrchestrator.class));

        OperatorPanelService.ConversationHistory history = service.history("poc:bia");

        assertThat(history.contactId()).isEqualTo("poc:bia");
        assertThat(history.ownership()).isEqualTo("HUMAN");
        assertThat(history.status()).isEqualTo("WAITING");
        assertThat(history.messages()).extracting(ReceptionMessage::text)
                .containsExactly("Preciso de ajuda");

        conversations.save(ReceptionConversation.start("conversation-ai", "poc:ana", NOW));
        assertThatThrownBy(() -> service.history("poc:ana"))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.NOT_HUMAN);
    }

    @Test
    void assumesAWaitingConversationIdempotentlyWithoutSendingAnything() {
        MemoryConversations conversations = new MemoryConversations();
        conversations.save(human("conversation-human", "poc:bia", "dúvida técnica", NOW));
        MemoryAttendance attendance = new MemoryAttendance();
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, new MemoryTranscript(), attendance,
                new MemoryAddresses(), whatsapp, mock(ReceptionOrchestrator.class));

        OperatorPanelService.AttendanceReceipt first = service.assume("poc:bia");
        OperatorPanelService.AttendanceReceipt replay = service.assume("poc:bia");

        assertThat(first.status()).isEqualTo("ASSUMED");
        assertThat(first.duplicate()).isFalse();
        assertThat(replay.duplicate()).isTrue();
        assertThat(replay.assumedAt()).isEqualTo(first.assumedAt());
        assertThat(attendance.saved).hasSize(1);
        assertThat(whatsapp.sent).isEmpty();
    }

    @Test
    void sendsHumanResponseToTheSameRecipientAndReplaysIdempotently() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(inboundAt(human, "customer-1", NOW.minusSeconds(3600)));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, attendance, addresses, whatsapp,
                mock(ReceptionOrchestrator.class));

        OperatorPanelService.SendReceipt first = service.send("wa:abc", "operator-1",
                "Vou verificar com a arquiteta.", NOW);
        OperatorPanelService.SendReceipt replay = service.send("wa:abc", "operator-1",
                "texto diferente não substitui", NOW.plusSeconds(1));

        assertThat(first.status()).isEqualTo("SENT");
        assertThat(first.duplicate()).isFalse();
        assertThat(replay.duplicate()).isTrue();
        assertThat(whatsapp.sent).containsExactly(new Sent("5511999999999", "Vou verificar com a arquiteta."));
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND
                        && message.senderType() == ReceptionMessageSender.HUMAN)
                .singleElement().satisfies(message -> {
                    assertThat(message.text()).isEqualTo("Vou verificar com a arquiteta.");
                    assertThat(message.contactId()).isEqualTo("wa:abc");
                });
    }

    @Test
    void recordsSyntheticPocRepliesWithoutCallingTheWhatsAppProvider() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-poc", "poc:ana", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryTranscript transcript = new MemoryTranscript();
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, attendance,
                new MemoryAddresses(), whatsapp, mock(ReceptionOrchestrator.class));

        OperatorPanelService.SendReceipt receipt = service.send("poc:ana", "operator-poc-1",
                "Resposta simulada da arquiteta.", NOW);

        assertThat(receipt.status()).isEqualTo("SENT");
        assertThat(whatsapp.sent).isEmpty();
        assertThat(transcript.messages).filteredOn(message ->
                        message.senderType() == ReceptionMessageSender.HUMAN)
                .singleElement().extracting(ReceptionMessage::text)
                .isEqualTo("Resposta simulada da arquiteta.");
    }

    @Test
    void refusesManualSendWhenTheCustomerWindowIsClosedUsingServerClock() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(inboundAt(human, "customer-24h", NOW.minus(java.time.Duration.ofHours(24))));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, attendance, addresses, whatsapp,
                mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.send("wa:abc", "operator-window", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.WINDOW_CLOSED);
        assertThat(whatsapp.sent).isEmpty();
        assertThat(transcript.messages).filteredOn(message ->
                message.senderType() == ReceptionMessageSender.HUMAN).isEmpty();
    }

    @Test
    void refusesManualSendWhenTheConversationHasNoGenuineCustomerInbound() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(message(human, "outbound-1", ReceptionMessageSender.URBA, "Olá"));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, attendance, addresses, whatsapp,
                mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.send("wa:abc", "operator-window", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.WINDOW_CLOSED);
        assertThat(whatsapp.sent).isEmpty();
    }

    @Test
    void doesNotUseAnotherConversationsRecentInboundAsWindowEvidence() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionConversation other = ReceptionConversation.start("other-conversation", "poc:other", NOW);
        transcript.appendIfAbsent(message(other, "customer-other",
                ReceptionMessageSender.CONTACT, "Oi", NOW.minusSeconds(60)));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, attendance, addresses, whatsapp,
                mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.send("wa:abc", "operator-window", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.WINDOW_CLOSED);
        assertThat(whatsapp.sent).isEmpty();
    }

    @Test
    void refusesToSendBeforeTheConversationIsAssumedOrWhenThereIsNoRecipient() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryTranscript transcript = new MemoryTranscript();
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        OperatorPanelService service = service(conversations, transcript, new MemoryAttendance(),
                new MemoryAddresses(), whatsapp, mock(ReceptionOrchestrator.class));

        MemoryAttendance duty = new MemoryAttendance();
        duty.save(HumanAttendance.assumed(human.id(), NOW));
        OperatorPanelService assumed = service(conversations, transcript, duty,
                new MemoryAddresses(), whatsapp, mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.send("wa:abc", "operator-1", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.NOT_ASSUMED);
        assertThatThrownBy(() -> assumed.send("wa:abc", "operator-2", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.RECIPIENT_UNAVAILABLE);
        assertThat(whatsapp.sent).isEmpty();
        assertThat(transcript.messages).isEmpty();
    }

    @Test
    void doesNotRecordAHumanMessageThatTheChannelRejected() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(inboundAt(human, "customer-1", NOW.minusSeconds(3600)));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        whatsapp.failure = new IllegalStateException("provider down");
        OperatorPanelService service = service(conversations, transcript, attendance, addresses, whatsapp,
                mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.send("wa:abc", "operator-failure", "Oi", NOW))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.SEND_FAILED);
        assertThat(transcript.messages).filteredOn(message ->
                message.senderType() == ReceptionMessageSender.HUMAN).isEmpty();
    }

    @Test
    void refusesToReturnAConversationThatWasNotAssumed() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        OperatorPanelService service = service(conversations, new MemoryTranscript(), new MemoryAttendance(),
                new MemoryAddresses(), new RecordingWhatsApp(), mock(ReceptionOrchestrator.class));

        assertThatThrownBy(() -> service.returnToUrba("wa:abc", "return-1", human.version()))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.NOT_ASSUMED);
    }

    @Test
    void returnsToUrbaThroughTheExistingResumeContractAndSendsAtMostOneProactiveMessage() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(inboundAt(human, "customer-1", NOW.minusSeconds(3600)));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        ReceptionOrchestrator orchestrator = mock(ReceptionOrchestrator.class);
        org.mockito.Mockito.when(orchestrator.returnToUrba(
                        org.mockito.ArgumentMatchers.eq("wa:abc"),
                        org.mockito.ArgumentMatchers.eq("return-1"),
                        org.mockito.ArgumentMatchers.eq(3L),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new ReceptionOrchestrator.ResumeReceipt(
                        "resume-1", ResumeStatus.COMPLETED, "URBA",
                        "Vamos seguir com o briefing.", false, "Vamos seguir com o briefing."));
        OperatorPanelService service = service(conversations, transcript, attendance,
                addresses, whatsapp, orchestrator);

        ReceptionOrchestrator.ResumeReceipt receipt = service.returnToUrba("wa:abc", "return-1", 3L);

        assertThat(receipt.ownership()).isEqualTo("URBA");
        assertThat(whatsapp.sent).containsExactly(new Sent("5511999999999", "Vamos seguir com o briefing."));
        assertThat(attendance.findByConversationId(human.id())).isEmpty();
        org.mockito.Mockito.verify(orchestrator).returnToUrba(
                org.mockito.ArgumentMatchers.eq("wa:abc"),
                org.mockito.ArgumentMatchers.eq("return-1"),
                org.mockito.ArgumentMatchers.eq(3L),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void returnsOwnershipToUrbaWithoutAnyOutwardTextWhenTheWindowIsClosed() {
        MemoryConversations conversations = new MemoryConversations();
        ReceptionConversation human = human("conversation-human", "wa:abc", "dúvida técnica", NOW);
        conversations.save(human);
        MemoryAttendance attendance = new MemoryAttendance();
        attendance.save(HumanAttendance.assumed(human.id(), NOW));
        MemoryAddresses addresses = new MemoryAddresses();
        addresses.remember("wa:abc", "5511999999999");
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.appendIfAbsent(inboundAt(human, "customer-24h", NOW.minus(java.time.Duration.ofHours(24))));
        RecordingWhatsApp whatsapp = new RecordingWhatsApp();
        ReceptionOrchestrator orchestrator = mock(ReceptionOrchestrator.class);
        org.mockito.Mockito.when(orchestrator.returnToUrba(
                        org.mockito.ArgumentMatchers.eq("wa:abc"),
                        org.mockito.ArgumentMatchers.eq("return-closed"),
                        org.mockito.ArgumentMatchers.eq(3L),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new ReceptionOrchestrator.ResumeReceipt(
                        "resume-closed", ResumeStatus.COMPLETED, "URBA", null, false, null));
        OperatorPanelService service = service(conversations, transcript, attendance,
                addresses, whatsapp, orchestrator);

        ReceptionOrchestrator.ResumeReceipt receipt = service.returnToUrba("wa:abc", "return-closed", 3L);

        assertThat(receipt.ownership()).isEqualTo("URBA");
        assertThat(receipt.customerMessage()).isNull();
        assertThat(whatsapp.sent).isEmpty();
        assertThat(attendance.findByConversationId(human.id())).isEmpty();
    }

    private static OperatorPanelService service(MemoryConversations conversations,
                                                 MemoryTranscript transcript,
                                                 MemoryAttendance attendance,
                                                 MemoryAddresses addresses,
                                                 RecordingWhatsApp whatsapp,
                                                 ReceptionOrchestrator orchestrator) {
        return new OperatorPanelService(conversations, transcript, attendance, addresses, whatsapp,
                orchestrator, mock(HermesResumeGateway.class),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ReceptionConversation human(String conversationId, String contactId, String reason, Instant at) {
        ReceptionConversation conversation = ReceptionConversation.start(conversationId, contactId, at)
                .selectService("DECOR_INTERIORES", at);
        return conversation.requestHumanHandoff(reason, at);
    }

    private static ReceptionMessage inboundAt(ReceptionConversation conversation, String eventId, Instant at) {
        return message(conversation, eventId, ReceptionMessageSender.CONTACT, "Mensagem do cliente", at);
    }

    private static ReceptionMessage message(ReceptionConversation conversation, String eventId,
                                            ReceptionMessageSender sender, String text) {
        return message(conversation, eventId, sender, text, NOW);
    }

    private static ReceptionMessage message(ReceptionConversation conversation, String eventId,
                                            ReceptionMessageSender sender, String text, Instant at) {
        return new ReceptionMessage(eventId + "-id", eventId, "corr", conversation.id(),
                conversation.contactId(), sender == ReceptionMessageSender.CONTACT
                ? ReceptionMessageDirection.INBOUND : ReceptionMessageDirection.OUTBOUND,
                sender, ReceptionMessageType.TEXT, text, null, null, at);
    }

    private record Sent(String address, String text) { }

    private static final class MemoryConversations implements ReceptionConversationGateway {
        private final Map<String, ReceptionConversation> byContact = new HashMap<>();

        @Override public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.ofNullable(byContact.get(contactId));
        }

        @Override public ReceptionConversation save(ReceptionConversation conversation) {
            byContact.put(conversation.contactId(), conversation);
            return conversation;
        }

        @Override public List<ReceptionConversation> findByMode(ReceptionMode mode) {
            return byContact.values().stream().filter(conversation -> conversation.mode() == mode).toList();
        }
    }

    private static final class MemoryTranscript implements ReceptionTranscriptGateway {
        private final List<ReceptionMessage> messages = new ArrayList<>();

        @Override public boolean appendIfAbsent(ReceptionMessage message) {
            if (findByEventId(message.eventId()).isPresent()) return false;
            messages.add(message);
            return true;
        }

        @Override public Optional<ReceptionMessage> findByEventId(String eventId) {
            return messages.stream().filter(message -> message.eventId().equals(eventId)).findFirst();
        }

        @Override public List<ReceptionMessage> findByConversationId(String conversationId) {
            return messages.stream().filter(message -> message.conversationId().equals(conversationId)).toList();
        }
    }

    private static final class MemoryAttendance implements HumanAttendanceGateway {
        private final Map<String, HumanAttendance> values = new ConcurrentHashMap<>();
        private final List<HumanAttendance> saved = new ArrayList<>();

        @Override public Optional<HumanAttendance> findByConversationId(String conversationId) {
            return Optional.ofNullable(values.get(conversationId));
        }

        @Override public HumanAttendance save(HumanAttendance attendance) {
            saved.add(attendance);
            values.put(attendance.conversationId(), attendance);
            return attendance;
        }

        @Override public void deleteByConversationId(String conversationId) {
            values.remove(conversationId);
        }

        @Override public boolean claim(HumanAttendance attendance) {
            return values.putIfAbsent(attendance.conversationId(), attendance) == null;
        }

        @Override public List<HumanAttendance> findUnattributed() {
            return values.values().stream().filter(attendance -> attendance.operatorId() == null).toList();
        }

        @Override public boolean deleteUnattributed(String conversationId) {
            return removeIf(conversationId, attendance -> attendance.operatorId() == null);
        }

        @Override public List<HumanAttendance> findByOperatorId(String operatorId) {
            return values.values().stream().filter(attendance -> belongsTo(attendance, operatorId)).toList();
        }

        @Override public boolean releaseOwnedBy(String conversationId, String operatorId) {
            return removeIf(conversationId, attendance -> belongsTo(attendance, operatorId));
        }

        @Override public boolean releaseIfUnchanged(HumanAttendance expected) {
            return values.remove(expected.conversationId(), expected);
        }

        private boolean removeIf(String conversationId, Predicate<HumanAttendance> condition) {
            HumanAttendance current = values.get(conversationId);
            return current != null && condition.test(current) && values.remove(conversationId, current);
        }

        private boolean belongsTo(HumanAttendance attendance, String operatorId) {
            return attendance.status() == HumanAttendanceStatus.ASSUMED
                    && operatorId != null && operatorId.equals(attendance.operatorId());
        }
    }

    private static final class MemoryAddresses implements ChannelAddressGateway {
        private final Map<String, String> values = new HashMap<>();

        @Override public void remember(String contactId, String normalizedAddress) {
            values.put(contactId, normalizedAddress);
        }

        @Override public Optional<String> findAddress(String contactId) {
            return Optional.ofNullable(values.get(contactId));
        }
    }

    private static final class RecordingWhatsApp implements WhatsAppMessageGateway {
        private final List<Sent> sent = new ArrayList<>();
        private RuntimeException failure;

        @Override public void sendTextMessage(String phoneNumber, String bodyText) {
            if (failure != null) throw failure;
            sent.add(new Sent(phoneNumber, bodyText));
        }

        @Override public void sendGreeting(String phoneNumber) { }
        @Override public void sendGuidedTriageOptions(String phoneNumber, List<ServiceCatalogItem> availableServices) { }
        @Override public void sendDirectTriageOptions(String phoneNumber, List<ServiceCatalogItem> availableServices) { }
        @Override public void sendServicePresentation(String phoneNumber, ServiceCatalogItem selectedService) { }
        @Override public void sendTermsOfUse(String phoneNumber) { }
        @Override public void sendPaymentMethodOptions(String phoneNumber) { }
        @Override public void sendPaymentLink(String phoneNumber, ServiceCatalogItem selectedService) { }
        @Override public void sendClosingMessage(String phoneNumber) { }
        @Override public void sendHumanHandoffAcknowledgement(String phoneNumber) { }
        @Override public void sendUnknownInputFallback(String phoneNumber) { }
    }
}
