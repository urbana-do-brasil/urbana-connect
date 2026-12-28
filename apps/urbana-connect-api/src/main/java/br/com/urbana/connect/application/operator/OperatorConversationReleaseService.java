package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Administrative release of conversations assigned to an operator. Release
 * only removes the attendance record: conversation mode stays HUMAN, history,
 * version and the paused Urba state are preserved. Deactivation uses a durable
 * per-account job retried on repetition; individual release is CEO-only and
 * audited. All per-conversation mutations share the durable conversation lock.
 */
public final class OperatorConversationReleaseService {
    private static final Logger AUDIT =
            LoggerFactory.getLogger(OperatorConversationReleaseService.class);
    public static final int MAX_REASON_LENGTH = 500;
    private static final int MAX_RELEASE_PASSES = 3;

    private final ReceptionConversationGateway conversations;
    private final HumanAttendanceGateway attendance;
    private final OperatorConversationLock locks;
    private final OperatorAccountReleaseStore jobs;
    private final Clock clock;

    public OperatorConversationReleaseService(ReceptionConversationGateway conversations,
                                              HumanAttendanceGateway attendance,
                                              OperatorConversationLock locks,
                                              OperatorAccountReleaseStore jobs,
                                              Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.locks = Objects.requireNonNull(locks, "locks");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public ConversationReleaseReceipt releaseConversation(String contactId, String actorId,
                                                          String reason) {
        if (actorId == null || actorId.isBlank()) {
            throw new IllegalArgumentException("actorId must not be blank");
        }
        if (contactId == null || contactId.isBlank()) {
            throw new IllegalArgumentException("contactId must not be blank");
        }
        String cleanReason = reason == null ? "" : reason.strip();
        if (cleanReason.isEmpty() || cleanReason.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException("reason is invalid");
        }
        Optional<ReceptionConversation> initial;
        try {
            initial = conversations.findByContactId(contactId);
        } catch (RuntimeException failure) {
            audit(actorId, "-", "-", "error");
            throw failure;
        }
        if (initial.isEmpty()) {
            audit(actorId, "-", "-", "not_found");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_FOUND,
                    "Conversa não encontrada.");
        }
        String conversationId = initial.get().id();
        try {
            return locks.withLock(conversationId,
                    () -> releaseConversationLocked(contactId, actorId));
        } catch (OperatorPanelException failure) {
            throw failure;
        } catch (OperatorConversationLock.BusyException busy) {
            audit(actorId, "-", conversationId, "conflict");
            throw new OperatorPanelException(OperatorPanelException.Code.CONFLICT,
                    "A conversa está sendo alterada por outra operação. Tente novamente.");
        } catch (RuntimeException failure) {
            audit(actorId, "-", conversationId, "error");
            throw failure;
        }
    }

    private ConversationReleaseReceipt releaseConversationLocked(String contactId, String actorId) {
        Optional<ReceptionConversation> found;
        try {
            found = conversations.findByContactId(contactId);
        } catch (RuntimeException failure) {
            audit(actorId, "-", "-", "error");
            throw failure;
        }
        if (found.isEmpty()) {
            audit(actorId, "-", "-", "not_found");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_FOUND,
                    "Conversa não encontrada.");
        }
        ReceptionConversation conversation = found.get();
        if (conversation.mode() != ReceptionMode.HUMAN) {
            audit(actorId, "-", conversation.id(), "not_human");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        Optional<HumanAttendance> current;
        try {
            current = attendance.findByConversationId(conversation.id());
        } catch (RuntimeException failure) {
            audit(actorId, "-", conversation.id(), "error");
            throw failure;
        }
        if (current.isEmpty() || current.get().status() != HumanAttendanceStatus.ASSUMED) {
            audit(actorId, "-", conversation.id(), "not_assumed");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_ASSUMED,
                    "A conversa não está assumida por ninguém.");
        }
        String previousOperator = current.get().operatorId() == null ? "-" : current.get().operatorId();
        boolean released;
        try {
            released = attendance.releaseIfUnchanged(current.get());
        } catch (RuntimeException failure) {
            audit(actorId, previousOperator, conversation.id(), "error");
            throw failure;
        }
        if (!released) {
            audit(actorId, previousOperator, conversation.id(), "conflict");
            throw new OperatorPanelException(OperatorPanelException.Code.CONFLICT,
                    "A conversa foi alterada antes da liberação. Tente novamente.");
        }
        Instant now = clock.instant();
        audit(actorId, previousOperator, conversation.id(), "released");
        return new ConversationReleaseReceipt(contactId, "WAITING", now);
    }

    public ReleaseSummary releaseAllForDeactivatedAccount(String actorId, String accountId) {
        require(actorId, "actorId");
        require(accountId, "accountId");
        jobs.startOrReset(accountId, actorId, clock.instant());
        return processPending(actorId, accountId);
    }

    public Optional<ReleaseSummary> recoverPendingRelease(String actorId, String accountId) {
        require(actorId, "actorId");
        require(accountId, "accountId");
        Optional<OperatorAccountReleaseStore.Job> job = jobs.find(accountId);
        if (job.isPresent() && job.get().pending()) {
            return Optional.of(processPending(actorId, accountId));
        }
        List<HumanAttendance> remaining = attendance.findByOperatorId(accountId).stream()
                .filter(current -> current.status() == HumanAttendanceStatus.ASSUMED)
                .toList();
        if (!remaining.isEmpty()) {
            jobs.startOrReset(accountId, actorId, clock.instant());
            return Optional.of(processPending(actorId, accountId));
        }
        return Optional.empty();
    }

    private ReleaseSummary processPending(String actorId, String accountId) {
        jobs.recordAttempt(accountId, clock.instant());
        int totalExamined = 0;
        int totalReleased = 0;
        int totalSkipped = 0;
        try {
            boolean converged = false;
            for (int pass = 0; pass < MAX_RELEASE_PASSES; pass++) {
                List<HumanAttendance> owned = attendance.findByOperatorId(accountId).stream()
                        .filter(current -> current.status() == HumanAttendanceStatus.ASSUMED)
                        .toList();
                if (owned.isEmpty()) {
                    converged = true;
                    break;
                }
                for (HumanAttendance current : owned) {
                    totalExamined++;
                    boolean deleted;
                    try {
                        deleted = locks.withLock(current.conversationId(),
                                () -> attendance.releaseOwnedBy(current.conversationId(), accountId));
                    } catch (OperatorConversationLock.BusyException busy) {
                        throw busy;
                    }
                    if (deleted) {
                        totalReleased++;
                        auditAccount(actorId, accountId, current.conversationId(), "released");
                    } else {
                        Optional<HumanAttendance> after = attendance.findByConversationId(
                                current.conversationId());
                        if (after.isPresent()
                                && after.get().status() == HumanAttendanceStatus.ASSUMED) {
                            totalSkipped++;
                            auditAccount(actorId, accountId, current.conversationId(), "skipped_changed");
                        }
                    }
                }
            }
            if (!converged) {
                throw new IllegalStateException("account release did not converge");
            }
            jobs.recordOutcome(accountId, clock.instant(), totalExamined, totalReleased,
                    totalSkipped, true);
            auditSummary(actorId, accountId, "ok", totalExamined, totalReleased, totalSkipped);
            return new ReleaseSummary(totalExamined, totalReleased, totalSkipped);
        } catch (RuntimeException failure) {
            try {
                jobs.recordOutcome(accountId, clock.instant(), totalExamined, totalReleased,
                        totalSkipped, false);
            } catch (RuntimeException ignored) {
                // Keep the original failure; the job remains PENDING for the next retry.
            }
            auditSummary(actorId, accountId, "error", totalExamined, totalReleased, totalSkipped);
            throw failure;
        }
    }

    private void audit(String actorId, String subjectId, String conversationRef, String result) {
        AUDIT.info("event=operator_conversation_release at={} action=release_conversation actorId={} "
                        + "subjectId={} conversationRef={} result={}",
                clock.instant(), safe(actorId), safe(subjectId), safe(conversationRef), result);
    }

    private void auditAccount(String actorId, String accountId, String conversationRef, String result) {
        AUDIT.info("event=operator_conversation_release at={} action=account_deactivate actorId={} "
                        + "subjectId={} conversationRef={} result={}",
                clock.instant(), safe(actorId), safe(accountId), safe(conversationRef), result);
    }

    private void auditSummary(String actorId, String accountId, String result, int examined,
                              int released, int skipped) {
        AUDIT.info("event=operator_conversation_release at={} action=account_deactivate_summary "
                        + "actorId={} subjectId={} conversationRef=- result={} examined={} released={} skipped={}",
                clock.instant(), safe(actorId), safe(accountId), result, examined, released, skipped);
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "-" : value.replaceAll("[\\r\\n]", "_");
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public record ConversationReleaseReceipt(String contactId, String status, Instant releasedAt) { }

    public record ReleaseSummary(int examined, int released, int skipped) { }
}
