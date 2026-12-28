package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OperatorConversationReleaseServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void validatesContactActorAndReason() {
        OperatorConversationReleaseService service = service(
                mock(ReceptionConversationGateway.class), mock(HumanAttendanceGateway.class),
                passThroughLock(), mock(OperatorAccountReleaseStore.class));

        assertThatThrownBy(() -> service.releaseConversation("contact-1", " ", "motivo"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.releaseConversation(null, "ceo", "motivo"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "x".repeat(501)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.releaseAllForDeactivatedAccount(" ", "account-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.recoverPendingRelease("ceo", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void auditsLookupAndLockFailuresWithoutReleasingAnything() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReleaseService service = service(conversations, attendance,
                passThroughLock(), mock(OperatorAccountReleaseStore.class));
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(conversations).findByContactId("contact-1");
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOf(IllegalStateException.class);

        org.mockito.Mockito.doReturn(Optional.of(humanConversation("conv-1", "contact-1")))
                .when(conversations).findByContactId("contact-1");
        OperatorConversationLock busyLock = mock(OperatorConversationLock.class);
        when(busyLock.withLock(anyString(), any())).thenThrow(new OperatorConversationLock.BusyException());
        assertThatThrownBy(() -> service(conversations, attendance, busyLock,
                mock(OperatorAccountReleaseStore.class)).releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.CONFLICT));

        OperatorConversationLock brokenLock = mock(OperatorConversationLock.class);
        when(brokenLock.withLock(anyString(), any())).thenThrow(new IllegalStateException("lock store down"));
        assertThatThrownBy(() -> service(conversations, attendance, brokenLock,
                mock(OperatorAccountReleaseStore.class)).releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsMissingNotHumanNotAssumedAndConflictingRelease() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReleaseService service = service(conversations, attendance,
                passThroughLock(), mock(OperatorAccountReleaseStore.class));

        when(conversations.findByContactId("contact-missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.releaseConversation("contact-missing", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.NOT_FOUND));

        when(conversations.findByContactId("contact-ai")).thenReturn(Optional.of(
                ReceptionConversation.start("conv-ai", "contact-ai", NOW)));
        assertThatThrownBy(() -> service.releaseConversation("contact-ai", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.NOT_HUMAN));

        ReceptionConversation human = humanConversation("conv-1", "contact-1");
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.NOT_ASSUMED));

        HumanAttendance owned = HumanAttendance.assumedBy("conv-1", "operator-a", NOW);
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(owned));
        when(attendance.releaseIfUnchanged(owned)).thenReturn(false);
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.CONFLICT));
    }

    @Test
    void rethrowsWhenAttendanceReadOrConditionalReleaseFails() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReleaseService service = service(conversations, attendance,
                passThroughLock(), mock(OperatorAccountReleaseStore.class));
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(
                humanConversation("conv-1", "contact-1")));
        org.mockito.Mockito.doThrow(new IllegalStateException("read down"))
                .when(attendance).findByConversationId("conv-1");
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOf(IllegalStateException.class);

        HumanAttendance owned = HumanAttendance.assumedBy("conv-1", "operator-a", NOW);
        org.mockito.Mockito.doReturn(Optional.of(owned)).when(attendance).findByConversationId("conv-1");
        org.mockito.Mockito.doThrow(new IllegalStateException("write down"))
                .when(attendance).releaseIfUnchanged(owned);
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void releasesConversationAndAuditsPendingJobFailuresWhenOwnershipChanges() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorAccountReleaseStore jobs = mock(OperatorAccountReleaseStore.class);
        ReceptionConversation human = humanConversation("conv-1", "contact-1");
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(human));
        HumanAttendance owned = HumanAttendance.assumedBy("conv-1", "operator-a", NOW);
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(owned));
        when(attendance.releaseIfUnchanged(owned)).thenReturn(true);
        OperatorConversationReleaseService service = service(conversations, attendance,
                passThroughLock(), jobs);

        var receipt = service.releaseConversation("contact-1", "ceo", "motivo");
        assertThat(receipt.status()).isEqualTo("WAITING");
        assertThat(receipt.releasedAt()).isEqualTo(NOW);

        when(attendance.findByOperatorId("account-1")).thenReturn(List.of(owned));
        when(attendance.releaseOwnedBy("conv-1", "account-1")).thenReturn(false);
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                new HumanAttendance("conv-1", HumanAttendanceStatus.ASSUMED, "operator-a", NOW, NOW)));
        assertThatThrownBy(() -> service.releaseAllForDeactivatedAccount("ceo", "account-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("account release did not converge");
        verify(jobs).recordOutcome(eq("account-1"), eq(NOW), anyInt(), anyInt(), anyInt(), eq(false));
        verify(jobs).recordAttempt(eq("account-1"), eq(NOW));
    }

    @Test
    void recoversOnlyPendingOrStillOwnedJobs() {
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorAccountReleaseStore jobs = mock(OperatorAccountReleaseStore.class);
        OperatorConversationReleaseService service = service(mock(ReceptionConversationGateway.class),
                attendance, passThroughLock(), jobs);

        when(jobs.find("account-1")).thenReturn(Optional.of(new OperatorAccountReleaseStore.Job(
                "account-1", "ceo", "COMPLETED", NOW, NOW, 1, 0, 0, 0)));
        when(attendance.findByOperatorId("account-1")).thenReturn(List.of());
        assertThat(service.recoverPendingRelease("ceo", "account-1")).isEmpty();

        HumanAttendance owned = HumanAttendance.assumedBy("conv-1", "account-1", NOW);
        when(attendance.findByOperatorId("account-1")).thenReturn(List.of(owned));
        when(attendance.releaseOwnedBy("conv-1", "account-1")).thenReturn(true);
        when(attendance.findByOperatorId("account-1")).thenReturn(List.of(owned), List.of());
        assertThat(service.recoverPendingRelease("ceo", "account-1")).isPresent();
        verify(jobs).startOrReset(eq("account-1"), eq("ceo"), eq(NOW));
    }

    @Test
    void handlesLockedLookupFailuresAndLegacyUnattributedOwnership() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationReleaseService service = new OperatorConversationReleaseService(conversations,
                attendance, passThroughLock(), mock(OperatorAccountReleaseStore.class), null);
        ReceptionConversation human = humanConversation("conv-1", "contact-1");

        org.mockito.Mockito.doReturn(Optional.of(human)).doThrow(new IllegalStateException("reread down"))
                .when(conversations).findByContactId("contact-1");
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOf(IllegalStateException.class);

        org.mockito.Mockito.doReturn(Optional.of(human), Optional.empty())
                .when(conversations).findByContactId("contact-1");
        assertThatThrownBy(() -> service.releaseConversation("contact-1", "ceo", "motivo"))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.NOT_FOUND));

        HumanAttendance legacy = HumanAttendance.assumed("conv-1", NOW);
        org.mockito.Mockito.doReturn(Optional.of(human)).when(conversations).findByContactId("contact-1");
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(legacy));
        when(attendance.releaseIfUnchanged(legacy)).thenReturn(true);
        assertThat(service.releaseConversation("contact-1", "ceo", "motivo").status()).isEqualTo("WAITING");
    }

    @Test
    void retriesBusyReleaseAndKeepsTheOriginalFailureWhenJobRecordingAlsoFails() {
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorAccountReleaseStore jobs = mock(OperatorAccountReleaseStore.class);
        OperatorConversationLock busyLock = mock(OperatorConversationLock.class);
        when(busyLock.withLock(anyString(), any())).thenThrow(new OperatorConversationLock.BusyException());
        when(attendance.findByOperatorId("account-1")).thenReturn(List.of(
                HumanAttendance.assumedBy("conv-1", "account-1", NOW)));
        org.mockito.Mockito.doThrow(new IllegalStateException("job store down"))
                .when(jobs).recordOutcome(eq("account-1"), eq(NOW), anyInt(), anyInt(), anyInt(), eq(false));
        OperatorConversationReleaseService service = service(mock(ReceptionConversationGateway.class),
                attendance, busyLock, jobs);

        assertThatThrownBy(() -> service.releaseAllForDeactivatedAccount("ceo", "account-1"))
                .isInstanceOf(OperatorConversationLock.BusyException.class);
        verify(jobs).recordOutcome(eq("account-1"), eq(NOW), anyInt(), anyInt(), anyInt(), eq(false));
    }

    private static OperatorConversationReleaseService service(
            ReceptionConversationGateway conversations, HumanAttendanceGateway attendance,
            OperatorConversationLock lock, OperatorAccountReleaseStore jobs) {
        return new OperatorConversationReleaseService(conversations, attendance, lock, jobs, CLOCK);
    }

    private static OperatorConversationLock passThroughLock() {
        return new OperatorConversationLock() {
            @Override
            public <T> T withLock(String conversationId, Supplier<T> action) {
                return action.get();
            }
        };
    }

    private static ReceptionConversation humanConversation(String id, String contactId) {
        return new ReceptionConversation(id, contactId, ReceptionMode.HUMAN, CommercialStage.ICP,
                "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED, "handoff",
                NOW, NOW, 1);
    }
}
