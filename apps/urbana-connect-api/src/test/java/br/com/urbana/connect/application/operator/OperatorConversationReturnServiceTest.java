package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OperatorConversationReturnServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OperatorIdentity.Principal ACTOR =
            new OperatorIdentity.Principal("operator-a", "Atendente A", "a@example.test", "ATTENDANT");

    @Test
    void rejectsInvalidActorContactKeyAndVersionBeforeReadingStorage() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), mock(HumanAttendanceGateway.class),
                mock(OperatorConversationReturnStore.class), mock(OperatorConversationResumeProvider.class),
                passThroughLock());

        assertThatThrownBy(() -> service.returnToUrba("contact-1", "key", 1,
                new OperatorIdentity.Principal(" ", "Sem id", "x@example.test", "ATTENDANT")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.returnToUrba(" ", "key", 1, ACTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.returnToUrba("contact-1", " ", 1, ACTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.returnToUrba("contact-1", "k".repeat(129), 1, ACTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.returnToUrba("contact-1", "key", -1, ACTOR))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replaysReservedConflictingAndAlreadyCompletedOutcomes() {
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), mock(HumanAttendanceGateway.class), store,
                mock(OperatorConversationResumeProvider.class), passThroughLock());

        OperatorConversationReturnRecord reserved = OperatorConversationReturnRecord.reserve(
                "hash", ACTOR.id(), "contact-1", "conv-1", 1, NOW);
        when(store.find(anyString())).thenReturn(Optional.of(reserved));
        assertCode(() -> service.returnToUrba("contact-1", "key", 1, ACTOR),
                OperatorConversationReturnException.Code.IDEMPOTENCY_IN_PROGRESS);
        assertCode(() -> service.returnToUrba("contact-1", "key", 1,
                        new OperatorIdentity.Principal("operator-b", "B", "b@example.test", "ATTENDANT")),
                OperatorConversationReturnException.Code.IDEMPOTENCY_CONFLICT);

        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversation("conv-1", "contact-1", 7)));
        OperatorConversationReturnRecord conflict = reserved.complete(
                OperatorConversationReturnRecord.Outcome.VERSION_CONFLICT, "HUMAN", "NONE", null,
                7, "NOT_APPLICABLE", false, NOW);
        when(store.find(anyString())).thenReturn(Optional.of(conflict));
        assertThatThrownBy(() -> service.returnToUrba("contact-1", "key", 1, ACTOR))
                .isInstanceOfSatisfying(OperatorConversationReturnException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(OperatorConversationReturnException.Code.VERSION_CONFLICT);
                    assertThat(failure.currentVersion()).isEqualTo(7);
                });

        when(conversations.findByContactId("contact-1")).thenReturn(Optional.empty());
        OperatorConversationReturnRecord uncertain = reserved.complete(
                OperatorConversationReturnRecord.Outcome.UNCERTAIN, null, null, null, 0,
                "NOT_APPLICABLE", false, NOW);
        when(store.find(anyString())).thenReturn(Optional.of(uncertain));
        assertCode(() -> service.returnToUrba("contact-1", "key", 1, ACTOR),
                OperatorConversationReturnException.Code.RESULT_UNCERTAIN);

        assertResponse(service, store, reserved, OperatorConversationReturnRecord.Outcome.URBA_CONFIRMED,
                "confirmed");
        assertResponse(service, store, reserved, OperatorConversationReturnRecord.Outcome.URBA_ALREADY_RETURNED,
                "already_urba");
        assertResponse(service, store, reserved, OperatorConversationReturnRecord.Outcome.HUMAN_REFUSED,
                "resume_refused");
        assertResponse(service, store, reserved, OperatorConversationReturnRecord.Outcome.HUMAN_FAILED,
                "resume_failed");
    }

    @Test
    void reportsNotFoundAndLockConflictBeforeReserving() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        OperatorConversationReturnService missing = service(conversations,
                mock(ReceptionTranscriptGateway.class), mock(HumanAttendanceGateway.class), store,
                provider, passThroughLock());
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.empty());
        assertCode(() -> missing.returnToUrba("contact-1", "key", 1, ACTOR),
                OperatorConversationReturnException.Code.NOT_FOUND);

        OperatorConversationLock busyLock = mock(OperatorConversationLock.class);
        when(busyLock.withLock(anyString(), any())).thenThrow(
                new OperatorConversationLock.BusyException());
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversation("conv-1", "contact-1", 1)));
        OperatorConversationReturnService busy = service(conversations,
                mock(ReceptionTranscriptGateway.class), mock(HumanAttendanceGateway.class), store,
                provider, busyLock);
        assertCode(() -> busy.returnToUrba("contact-1", "key", 1, ACTOR),
                OperatorConversationReturnException.Code.CONFLICT);
    }

    @Test
    void validatesModeOwnershipAndVersionInsideTheLock() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store,
                mock(OperatorConversationResumeProvider.class), passThroughLock());
        when(store.find(anyString())).thenReturn(Optional.empty());

        when(conversations.findByContactId("contact-ai")).thenReturn(Optional.of(
                ReceptionConversation.start("conv-ai", "contact-ai", NOW)));
        assertCode(() -> service.returnToUrba("contact-ai", "key", 0, ACTOR),
                OperatorConversationReturnException.Code.NOT_HUMAN);

        ReceptionConversation human = humanConversation("conv-1", "contact-1", 2);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.empty());
        assertCode(() -> service.returnToUrba("contact-1", "key", 2, ACTOR),
                OperatorConversationReturnException.Code.NOT_ASSUMED);

        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", "operator-b", NOW)));
        assertCode(() -> service.returnToUrba("contact-1", "key", 2, ACTOR),
                OperatorConversationReturnException.Code.ALREADY_ASSUMED);

        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        assertThatThrownBy(() -> service.returnToUrba("contact-1", "key", 1, ACTOR))
                .isInstanceOfSatisfying(OperatorConversationReturnException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(OperatorConversationReturnException.Code.VERSION_CONFLICT);
                    assertThat(failure.currentVersion()).isEqualTo(2);
                });
    }

    @Test
    void replaysAReservationThatLosesTheStoreRace() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        ReceptionConversation human = humanConversation("conv-1", "contact-1", 2);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        OperatorConversationReturnRecord completed = OperatorConversationReturnRecord.reserve(
                        "hash", ACTOR.id(), "contact-1", "conv-1", 2, NOW)
                .complete(OperatorConversationReturnRecord.Outcome.URBA_CONFIRMED, "URBA",
                        "COMPLETED", "resume-1", 3, "SENT", true, NOW);
        when(store.find(anyString())).thenReturn(Optional.empty(), Optional.empty(), Optional.of(completed));
        when(store.reserve(any())).thenReturn(false);
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        OperatorConversationReturnService.ReturnResponse response =
                service.returnToUrba("contact-1", "key", 2, ACTOR);

        assertThat(response.duplicate()).isTrue();
        assertThat(response.result()).isEqualTo("confirmed");
    }

    @Test
    void recordsUncertainWhenTheResumeBlockCheckFailsAndPersistsIt() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        ReceptionConversation human = humanConversation("conv-1", "contact-1", 2);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(provider.resumeBlockReason()).thenThrow(new IllegalStateException("lookup failed"));
        when(store.complete(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(1));
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        assertCode(() -> service.returnToUrba("contact-1", "key", 2, ACTOR),
                OperatorConversationReturnException.Code.RESULT_UNCERTAIN);

        ArgumentCaptor<OperatorConversationReturnRecord> saved =
                ArgumentCaptor.forClass(OperatorConversationReturnRecord.class);
        verify(store).complete(anyString(), saved.capture());
        assertThat(saved.getValue().outcome()).isEqualTo(OperatorConversationReturnRecord.Outcome.UNCERTAIN);
    }

    @Test
    void keepsTheUncertainResultWhenSavingTheUncertaintyAlsoFails() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        ReceptionConversation human = humanConversation("conv-1", "contact-1", 2);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(provider.resumeBlockReason()).thenThrow(new IllegalStateException("lookup failed"));
        when(store.complete(anyString(), any())).thenThrow(new IllegalStateException("storage down"));
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        assertCode(() -> service.returnToUrba("contact-1", "key", 2, ACTOR),
                OperatorConversationReturnException.Code.RESULT_UNCERTAIN);
    }

    @Test
    void failsSafeToHumanWhenResumeIsBlockedAndReportsVersionRace() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        ReceptionConversation human = humanConversation("conv-1", "contact-1", 2);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(provider.resumeBlockReason()).thenReturn(Optional.of("RESUME_UNAVAILABLE"));
        when(conversations.saveExpected(any(), eq(2L))).thenAnswer(invocation -> invocation.getArgument(0));
        when(store.complete(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(1));
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        OperatorConversationReturnService.ReturnResponse response =
                service.returnToUrba("contact-1", "key", 2, ACTOR);

        assertThat(response.result()).isEqualTo("resume_failed");
        assertThat(response.ownership()).isEqualTo("HUMAN");
        verify(conversations, atLeastOnce()).saveExpected(any(), eq(2L));

        ReceptionConversation moved = humanConversation("conv-1", "contact-1", 3);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human), Optional.of(moved));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(store.complete(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(1));
        assertThatThrownBy(() -> service.returnToUrba("contact-1", "race-key", 2, ACTOR))
                .isInstanceOfSatisfying(OperatorConversationReturnException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(OperatorConversationReturnException.Code.VERSION_CONFLICT);
                    assertThat(failure.currentVersion()).isEqualTo(3);
                });
    }

    @Test
    void returnsAlreadyUrbaWithoutCallingTheProviderWhenTheConversationMovedToAi() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        when(conversations.findByContactId("contact-1")).thenReturn(
                Optional.of(humanConversation("conv-1", "contact-1", 2)),
                Optional.of(humanConversation("conv-1", "contact-1", 2)),
                Optional.of(ReceptionConversation.start("conv-1", "contact-1", NOW)));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(store.complete(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(1));
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        var response = service.returnToUrba("contact-1", "key", 2, ACTOR);

        assertThat(response.result()).isEqualTo("already_urba");
        assertThat(response.ownership()).isEqualTo("URBA");
        verify(provider, org.mockito.Mockito.never()).resumeBlockReason();
    }

    @Test
    void replaysResumeStatusesForTheSameKeyWithoutCallingTheProvider() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReturnStore store = mock(OperatorConversationReturnStore.class);
        OperatorConversationResumeProvider provider = mock(OperatorConversationResumeProvider.class);
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));
        when(store.find(anyString())).thenReturn(Optional.empty());
        when(store.reserve(any())).thenReturn(true);
        when(store.complete(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(1));
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversationWithResume("conv-1", "contact-1", 2,
                        br.com.urbana.connect.domain.reception.model.ResumeStatus.FAILED_SAFE, "key")));
        OperatorConversationReturnService service = service(conversations,
                mock(ReceptionTranscriptGateway.class), attendance, store, provider, passThroughLock());

        assertThat(service.returnToUrba("contact-1", "key", 2, ACTOR).result()).isEqualTo("resume_failed");

        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversationWithResume("conv-1", "contact-1", 2,
                        br.com.urbana.connect.domain.reception.model.ResumeStatus.RETURNED_TO_HUMAN, "key")));
        assertThat(service.returnToUrba("contact-1", "key", 2, ACTOR).result()).isEqualTo("resume_refused");

        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversationWithResume("conv-1", "contact-1", 2,
                        br.com.urbana.connect.domain.reception.model.ResumeStatus.SYNCHRONIZING, "key")));
        when(conversations.saveExpected(any(), eq(2L))).thenAnswer(invocation -> invocation.getArgument(0));
        assertThat(service.returnToUrba("contact-1", "key", 2, ACTOR).result()).isEqualTo("resume_failed");
        verify(provider, org.mockito.Mockito.never()).resumeBlockReason();
    }

    private static void assertResponse(OperatorConversationReturnService service,
                                       OperatorConversationReturnStore store,
                                       OperatorConversationReturnRecord reserved,
                                       OperatorConversationReturnRecord.Outcome outcome,
                                       String expectedResult) {
        OperatorConversationReturnRecord completed = reserved.complete(outcome, "URBA",
                "COMPLETED", "resume-1", 2, "NOT_APPLICABLE", false, NOW);
        when(store.find(anyString())).thenReturn(Optional.of(completed));
        OperatorConversationReturnService.ReturnResponse response =
                service.returnToUrba("contact-1", "key", 1, ACTOR);
        assertThat(response.result()).isEqualTo(expectedResult);
        assertThat(response.duplicate()).isTrue();
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                   OperatorConversationReturnException.Code code) {
        assertThatThrownBy(action).isInstanceOfSatisfying(OperatorConversationReturnException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static OperatorConversationReturnService service(
            ReceptionConversationGateway conversations, ReceptionTranscriptGateway transcript,
            HumanAttendanceGateway attendance, OperatorConversationReturnStore store,
            OperatorConversationResumeProvider provider, OperatorConversationLock lock) {
        return new OperatorConversationReturnService(conversations, transcript, attendance, store,
                provider, lock, CLOCK);
    }

    private static OperatorConversationLock passThroughLock() {
        return new OperatorConversationLock() {
            @Override
            public <T> T withLock(String conversationId, Supplier<T> action) {
                return action.get();
            }
        };
    }

    private static ReceptionConversation humanConversation(String id, String contactId, long version) {
        return new ReceptionConversation(id, contactId, ReceptionMode.HUMAN, CommercialStage.ICP,
                "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED, "handoff",
                NOW, NOW, version);
    }

    private static ReceptionConversation humanConversationWithResume(
            String id, String contactId, long version,
            br.com.urbana.connect.domain.reception.model.ResumeStatus status, String key) {
        return new ReceptionConversation(id, contactId, ReceptionMode.HUMAN, CommercialStage.ICP,
                "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED, "handoff",
                NOW, NOW, version, status, "resume-1", key, "checksum", 1, null, null, null);
    }
}
