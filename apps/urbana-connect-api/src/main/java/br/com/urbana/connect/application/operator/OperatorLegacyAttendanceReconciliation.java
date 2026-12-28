package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Repeatable migration reconciliation for legacy human attendances created
 * before operator attribution. For human conversations whose attendance has
 * no identifiable operator, the attendance record is removed so the
 * conversation returns to WAITING while the conversation mode, version and
 * transcript remain untouched. Non-human records are left intact and each
 * release is audited without conversation content.
 */
public final class OperatorLegacyAttendanceReconciliation {
    private static final Logger AUDIT =
            LoggerFactory.getLogger(OperatorLegacyAttendanceReconciliation.class);

    private final ReceptionConversationGateway conversations;
    private final HumanAttendanceGateway attendance;
    private final Clock clock;

    public OperatorLegacyAttendanceReconciliation(ReceptionConversationGateway conversations,
                                                  HumanAttendanceGateway attendance,
                                                  Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public ReconciliationReceipt reconcile(String actorId) {
        if (actorId == null || actorId.isBlank()) {
            throw new IllegalArgumentException("actorId must not be blank");
        }
        String actor = actorId.trim();
        try {
            List<HumanAttendance> legacy = attendance.findUnattributed();
            Set<String> humanConversationIds = conversations.findByMode(ReceptionMode.HUMAN).stream()
                    .map(ReceptionConversation::id)
                    .collect(Collectors.toSet());
            int examined = 0;
            int released = 0;
            int skipped = 0;
            for (HumanAttendance candidate : legacy) {
                if (!humanConversationIds.contains(candidate.conversationId())) {
                    continue;
                }
                examined++;
                if (attendance.deleteUnattributed(candidate.conversationId())) {
                    released++;
                    audit(actor, "reconcile", candidate.conversationId(), "released");
                } else {
                    skipped++;
                    audit(actor, "reconcile", candidate.conversationId(), "skipped_changed");
                }
            }
            auditSummary(actor, "ok", examined, released, skipped);
            return new ReconciliationReceipt(examined, released, skipped);
        } catch (RuntimeException failure) {
            auditSummary(actor, "error", 0, 0, 0);
            throw failure;
        }
    }

    private void audit(String actorId, String action, String conversationRef, String result) {
        AUDIT.info("event=operator_attendance_reconcile at={} action={} operatorId={} "
                        + "conversationRef={} result={}",
                clock.instant(), action, actorId, conversationRef, result);
    }

    private void auditSummary(String actorId, String result, int examined, int released, int skipped) {
        AUDIT.info("event=operator_attendance_reconcile at={} action=reconcile_summary operatorId={} "
                        + "conversationRef=- result={} examined={} released={} skipped={}",
                clock.instant(), actorId, result, examined, released, skipped);
    }

    public record ReconciliationReceipt(int examined, int released, int skipped) { }
}
