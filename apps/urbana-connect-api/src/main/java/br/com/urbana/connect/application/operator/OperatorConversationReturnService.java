package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.operator.OperatorConversationReturnException.Code;
import br.com.urbana.connect.application.operator.OperatorConversationReturnRecord.Outcome;
import br.com.urbana.connect.application.operator.OperatorConversationReturnRecord.State;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.application.reception.HermesSessionService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.ConversationVersionConflictException;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Session-authenticated return of a human conversation to Urba. The author is
 * always the operator resolved from the Connect session. Every request is
 * fingerprinted by author, contact, action and expected version; the key is
 * reserved durably before the resume adapter or channel is invoked, so an
 * identical retry recovers the stored result and an uncertain attempt is never
 * repeated automatically.
 */
public final class OperatorConversationReturnService {
    private static final Logger AUDIT =
            LoggerFactory.getLogger(OperatorConversationReturnService.class);
    private static final Logger LOGGER =
            LoggerFactory.getLogger(OperatorConversationReturnService.class);
    private static final Duration CUSTOMER_SERVICE_WINDOW = Duration.ofHours(24);
    private static final int RESUME_CONTRACT_VERSION = 1;
    private static final String SAFE_RESUME_FAILURE = "RESUME_UNAVAILABLE";
    private static final String AI_FUNDS_RESUME_FAILURE = "AI_FUNDS_EXHAUSTED";
    private static final String VERSION_CONFLICT_MESSAGE =
            "A conversa mudou; atualize o estado e confirme novamente.";
    private static final String UNCERTAIN_MESSAGE =
            "O resultado da devolução é incerto; a operação não será repetida automaticamente.";
    private static final ObjectMapper RESUME_JSON = new ObjectMapper()
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final HumanAttendanceGateway attendance;
    private final OperatorConversationReturnStore store;
    private final HermesResumeGateway resumeGateway;
    private final HermesSessionService hermesSessions;
    private final CustomerFactGateway facts;
    private final ChannelAddressGateway addresses;
    private final WhatsAppMessageGateway whatsapp;
    private final OperatorConversationLock locks;
    private final AiFundsGate aiFundsGate;
    private final Clock clock;
    private final Object[] keyLocks = new Object[64];

    public OperatorConversationReturnService(ReceptionConversationGateway conversations,
                                             ReceptionTranscriptGateway transcript,
                                             HumanAttendanceGateway attendance,
                                             OperatorConversationReturnStore store,
                                             HermesResumeGateway resumeGateway,
                                             HermesSessionService hermesSessions,
                                             CustomerFactGateway facts,
                                             ChannelAddressGateway addresses,
                                             WhatsAppMessageGateway whatsapp,
                                             OperatorConversationLock locks,
                                             AiFundsGate aiFundsGate,
                                             Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.store = Objects.requireNonNull(store, "store");
        this.resumeGateway = resumeGateway;
        this.hermesSessions = hermesSessions;
        this.facts = facts;
        this.addresses = addresses;
        this.whatsapp = whatsapp;
        this.locks = Objects.requireNonNull(locks, "locks");
        this.aiFundsGate = aiFundsGate;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        for (int index = 0; index < keyLocks.length; index++) {
            keyLocks[index] = new Object();
        }
    }

    public ReturnResponse returnToUrba(String contactId, String idempotencyKey,
                                       long expectedVersion, OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        if (actor.id() == null || actor.id().isBlank()) {
            throw new IllegalArgumentException("actor id must not be blank");
        }
        if (contactId == null || contactId.isBlank()) {
            throw new IllegalArgumentException("contactId must not be blank");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.trim().length() > 128) {
            throw new IllegalArgumentException("idempotencyKey is invalid");
        }
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion must be non-negative");
        }
        String normalizedKey = idempotencyKey.trim();
        String keyHash = sha256(normalizedKey);
        synchronized (lockFor(keyHash)) {
            Optional<OperatorConversationReturnRecord> existing = store.find(keyHash);
            if (existing.isPresent()) {
                return replay(existing.get(), actor, contactId, expectedVersion);
            }
            Optional<ReceptionConversation> found = conversations.findByContactId(contactId);
            if (found.isEmpty()) {
                audit(actor, "-", "-", "not_found", null, null);
                throw new OperatorConversationReturnException(Code.NOT_FOUND,
                        "Conversa não encontrada.");
            }
            String conversationId = found.get().id();
            try {
                return locks.withLock(conversationId, () -> executeLocked(
                        contactId, normalizedKey, keyHash, expectedVersion, actor));
            } catch (OperatorConversationLock.BusyException busy) {
                audit(actor, conversationId, "-", "conflict", null, null);
                throw new OperatorConversationReturnException(Code.CONFLICT,
                        "A conversa está sendo alterada por outra operação. Tente novamente.");
            }
        }
    }

    private ReturnResponse executeLocked(String contactId, String idempotencyKey, String keyHash,
                                         long expectedVersion, OperatorIdentity.Principal actor) {
        Optional<OperatorConversationReturnRecord> existing = store.find(keyHash);
        if (existing.isPresent()) {
            return replay(existing.get(), actor, contactId, expectedVersion);
        }
        Optional<ReceptionConversation> found = conversations.findByContactId(contactId);
        if (found.isEmpty()) {
            audit(actor, "-", "-", "not_found", null, null);
            throw new OperatorConversationReturnException(Code.NOT_FOUND, "Conversa não encontrada.");
        }
        ReceptionConversation conversation = found.get();
        if (conversation.mode() != ReceptionMode.HUMAN) {
            audit(actor, conversation.id(), "-", "not_human", null, null);
            throw new OperatorConversationReturnException(Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        Optional<HumanAttendance> currentAttendance =
                attendance.findByConversationId(conversation.id());
        if (currentAttendance.isEmpty()) {
            audit(actor, conversation.id(), "HUMAN->HUMAN", "not_assumed", null, null);
            throw new OperatorConversationReturnException(Code.NOT_ASSUMED,
                    "Assuma a conversa antes de devolvê-la.");
        }
        if (!actor.id().equals(currentAttendance.get().operatorId())) {
            audit(actor, conversation.id(), "HUMAN->HUMAN", "not_owner", null, null);
            throw new OperatorConversationReturnException(Code.ALREADY_ASSUMED,
                    "A conversa está em atendimento por outra pessoa.");
        }
        if (expectedVersion != conversation.version()) {
            audit(actor, conversation.id(), "HUMAN->HUMAN", "version_conflict",
                    conversation.resumeId(), "NOT_APPLICABLE");
            throw versionConflict(conversation, conversation.version());
        }
        Instant now = clock.instant();
        OperatorConversationReturnRecord reserved = OperatorConversationReturnRecord.reserve(
                keyHash, actor.id(), contactId, conversation.id(), expectedVersion, now);
        if (!store.reserve(reserved)) {
            OperatorConversationReturnRecord raced = store.find(keyHash)
                    .orElseThrow(() -> new IllegalStateException(
                            "return reservation disappeared after duplicate key"));
            return replay(raced, actor, contactId, expectedVersion);
        }
        try {
            TransitionResult transition = executeTransition(contactId, idempotencyKey, expectedVersion,
                    actor, conversation);
            if (transition.outcome == Outcome.URBA_CONFIRMED
                    || transition.outcome == Outcome.URBA_ALREADY_RETURNED) {
                attendance.deleteIfOwnedBy(conversation.id(), actor.id());
            }
            Instant finishedAt = clock.instant();
            OperatorConversationReturnRecord completed = reserved.complete(
                    transition.outcome, transition.ownership, transition.resumeStatus,
                    transition.resumeId, transition.version, transition.proactiveStatus,
                    transition.proactiveDelivered, finishedAt);
            OperatorConversationReturnRecord saved = store.complete(keyHash, completed);
            audit(actor, saved.conversationId(), transitionFor(saved.outcome()), resultFor(saved.outcome()),
                    saved.resumeId(), saved.proactiveStatus());
            return responseFrom(saved, false);
        } catch (ReturnRace race) {
            if (race.conversation != null && race.conversation.mode() == ReceptionMode.AI) {
                try {
                    attendance.deleteIfOwnedBy(conversation.id(), actor.id());
                } catch (RuntimeException ignored) {
                    // The conversation is already Urba-owned; a stale attendance
                    // is hidden from the queue by the AI mode itself.
                }
                Instant finishedAt = clock.instant();
                OperatorConversationReturnRecord completed = reserved.complete(
                        Outcome.URBA_ALREADY_RETURNED, "URBA",
                        race.conversation.resumeStatus().name(), race.conversation.resumeId(),
                        race.conversation.version(), "NOT_APPLICABLE", false, finishedAt);
                OperatorConversationReturnRecord saved = store.complete(keyHash, completed);
                audit(actor, saved.conversationId(), "HUMAN->URBA", resultFor(saved.outcome()),
                        saved.resumeId(), saved.proactiveStatus());
                return responseFrom(saved, false);
            }
            Instant finishedAt = clock.instant();
            String resumeStatus = race.conversation == null ? ResumeStatus.NONE.name()
                    : race.conversation.resumeStatus().name();
            String resumeId = race.conversation == null ? null : race.conversation.resumeId();
            OperatorConversationReturnRecord completed = reserved.complete(
                    Outcome.VERSION_CONFLICT, "HUMAN", resumeStatus, resumeId,
                    race.currentVersion, "NOT_APPLICABLE", false, finishedAt);
            store.complete(keyHash, completed);
            audit(actor, conversation.id(), "HUMAN->HUMAN", "version_conflict",
                    resumeId, "NOT_APPLICABLE");
            throw versionConflict(race.conversation, race.currentVersion);
        } catch (RuntimeException failure) {
            Instant finishedAt = clock.instant();
            try {
                store.complete(keyHash, reserved.complete(Outcome.UNCERTAIN, null, null,
                        null, 0, "NOT_APPLICABLE", false, finishedAt));
            } catch (RuntimeException ignored) {
                // Leaving the reservation untouched also prevents automatic retry.
            }
            audit(actor, conversation.id(), "-", "uncertain", null, "NOT_APPLICABLE");
            LOGGER.warn("return transition result uncertain conversationRef={} reason={}",
                    conversation.id(), failure.getClass().getSimpleName());
            throw new OperatorConversationReturnException(Code.RESULT_UNCERTAIN, UNCERTAIN_MESSAGE);
        }
    }

    private ReturnResponse replay(OperatorConversationReturnRecord record,
                                  OperatorIdentity.Principal actor, String contactId,
                                  long expectedVersion) {
        if (!record.matches(actor.id(), contactId,
                OperatorConversationReturnRecord.ACTION_RETURN_TO_URBA, expectedVersion)) {
            audit(actor, "-", "-", "idempotency_conflict", null, null);
            throw new OperatorConversationReturnException(Code.IDEMPOTENCY_CONFLICT,
                    "A chave de idempotência já foi usada com outros dados.");
        }
        if (record.state() == State.RESERVED) {
            audit(actor, record.conversationId(), "-", "idempotency_in_progress",
                    record.resumeId(), "NOT_APPLICABLE");
            throw new OperatorConversationReturnException(Code.IDEMPOTENCY_IN_PROGRESS,
                    "A devolução desta conversa está em andamento ou pendente; "
                            + "não será repetida automaticamente.");
        }
        if (record.outcome() == Outcome.VERSION_CONFLICT) {
            Optional<ReceptionConversation> current = conversations.findByContactId(record.contactId());
            long currentVersion = current.map(ReceptionConversation::version)
                    .orElse(record.resultingVersion());
            audit(actor, record.conversationId(), "HUMAN->HUMAN", "idempotent",
                    record.resumeId(), "NOT_APPLICABLE");
            throw versionConflict(current.orElse(null), currentVersion);
        }
        if (record.outcome() == Outcome.UNCERTAIN) {
            audit(actor, record.conversationId(), "-", "idempotent", null, "NOT_APPLICABLE");
            throw new OperatorConversationReturnException(Code.RESULT_UNCERTAIN, UNCERTAIN_MESSAGE);
        }
        audit(actor, record.conversationId(), transitionFor(record.outcome()),
                "idempotent", record.resumeId(), record.proactiveStatus());
        return responseFrom(record, true);
    }

    private TransitionResult executeTransition(String contactId, String idempotencyKey,
                                                long expectedVersion,
                                                OperatorIdentity.Principal actor,
                                                ReceptionConversation loaded) {
        ReceptionConversation conversation = conversations.findByContactId(contactId).orElse(loaded);
        if (conversation.mode() == ReceptionMode.AI) {
            return transitionAlreadyUrba(conversation);
        }
        if (conversation.mode() != ReceptionMode.HUMAN) {
            throw new ReturnRace(conversation, conversation.version());
        }
        if (expectedVersion != conversation.version()) {
            throw new ReturnRace(conversation, conversation.version());
        }
        if (idempotencyKey.equals(conversation.resumeIdempotencyKey())
                && (conversation.resumeStatus() == ResumeStatus.FAILED_SAFE
                || conversation.resumeStatus() == ResumeStatus.SYNCHRONIZING
                || conversation.resumeStatus() == ResumeStatus.DECIDING)) {
            return transitionHumanFailed(conversation);
        }
        if (idempotencyKey.equals(conversation.resumeIdempotencyKey())
                && conversation.resumeStatus() == ResumeStatus.RETURNED_TO_HUMAN) {
            return transitionHumanRefused(conversation);
        }
        if (conversation.resumeStatus() == ResumeStatus.SYNCHRONIZING
                || conversation.resumeStatus() == ResumeStatus.DECIDING) {
            return transitionHumanFailed(conversation);
        }
        if (resumeGateway == null) {
            return failSafeHuman(contactId, conversation, SAFE_RESUME_FAILURE);
        }
        if (aiFundsGate != null && !aiFundsGate.paidInferenceAllowed()) {
            return failSafeHuman(contactId, conversation, AI_FUNDS_RESUME_FAILURE);
        }
        List<ReceptionMessage> messages = transcript.findByConversationId(conversation.id()).stream()
                .sorted(Comparator.comparing(ReceptionMessage::createdAt)
                        .thenComparing(ReceptionMessage::eventId))
                .toList();
        Instant snapshotAt = clock.instant();
        List<CustomerFact> currentFacts = facts == null ? List.of()
                : facts.findCurrentByContactId(contactId, snapshotAt).stream()
                .filter(fact -> fact.isCurrentAt(snapshotAt)).toList();
        String resumeId = UUID.nameUUIDFromBytes((conversation.id() + ":" + idempotencyKey)
                .getBytes(StandardCharsets.UTF_8)).toString();
        List<HermesResumeGateway.ContextMessage> typedMessages = resumeMessages(messages);
        String checksum = resumeChecksum(typedMessages);
        ReceptionConversation synchronizing;
        try {
            synchronizing = conversations.saveExpected(conversation.beginResume(
                    resumeId, idempotencyKey, checksum, messages.size(), snapshotAt),
                    conversation.version());
        } catch (ConversationVersionConflictException race) {
            throw race(contactId, expectedVersion);
        }
        ReceptionConversation state = synchronizing;
        boolean synthetic = isSyntheticContact(contactId);
        AtomicReference<HermesResumeGateway.Action> providerAction = new AtomicReference<>();
        HermesResumeGateway tracking = trackingGateway(resumeGateway, providerAction);
        HermesResumeGateway effectiveGateway = synthetic ? tracking
                : new WindowGuardedResumeGateway(tracking,
                () -> customerWindowOpen(conversation.id()));
        try {
            String sessionId = resolveSessionId(contactId);
            HermesResumeGateway.ResumeContext context = new HermesResumeGateway.ResumeContext(
                    RESUME_CONTRACT_VERSION, resumeId, conversation.id(), "sync:" + idempotencyKey,
                    "FULL", synchronizing.version(), messages.size(), checksum,
                    typedMessages, resumeFacts(currentFacts));
            HermesResumeGateway.ContextSyncReceipt receipt =
                    effectiveGateway.synchronize(sessionId, context);
            requireCompleteContextReceipt(receipt, context);
            ReceptionConversation deciding;
            try {
                deciding = conversations.saveExpected(
                        synchronizing.markResumeDeciding(clock.instant()), synchronizing.version());
            } catch (ConversationVersionConflictException race) {
                throw race(contactId, expectedVersion);
            }
            state = deciding;
            Map<String, Object> directive = resumeDirective(deciding);
            HermesResumeGateway.ResumeDecision decision = effectiveGateway.decide(sessionId,
                    new HermesResumeGateway.ResumeCommand(RESUME_CONTRACT_VERSION, resumeId,
                            conversation.id(), "decide:" + idempotencyKey, receipt, directive));
            if (decision == null || decision.action() == null) {
                return failSafeHuman(contactId, state, "INVALID_RESUME_DECISION");
            }
            if (decision.action() == HermesResumeGateway.Action.RETURN_TO_HUMAN) {
                ReceptionConversation human;
                try {
                    human = conversations.saveExpected(deciding.returnResumeToHuman(
                            "retomada devolvida à arquiteta", clock.instant()), deciding.version());
                } catch (ConversationVersionConflictException race) {
                    throw race(contactId, expectedVersion);
                }
                return transitionHumanRefused(human);
            }
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE
                    && !provenResumeStep(deciding, decision)) {
                return failSafeHuman(contactId, state, "UNPROVEN_RESUME_STEP");
            }
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE
                    && !safeResumeMessage(decision.message())) {
                return failSafeHuman(contactId, state, "UNSAFE_RESUME_MESSAGE");
            }
            ReceptionConversation completed;
            try {
                completed = conversations.saveExpected(deciding.completeResume(
                        decision.action().name(), decision.message(), clock.instant()),
                        deciding.version());
            } catch (ConversationVersionConflictException race) {
                throw race(contactId, expectedVersion);
            }
            state = completed;
            String proactiveStatus;
            boolean proactiveDelivered = false;
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE) {
                appendResumeOutbound(completed, resumeId, decision.message());
                ProactiveDelivery delivery = deliverProactive(contactId, completed.id(),
                        decision.message(), synthetic);
                proactiveStatus = delivery.status();
                proactiveDelivered = delivery.delivered();
            } else if (providerAction.get() == HermesResumeGateway.Action.SEND_MESSAGE) {
                proactiveStatus = "SKIPPED_WINDOW_CLOSED";
            } else {
                proactiveStatus = "NOT_APPLICABLE";
            }
            return new TransitionResult(Outcome.URBA_CONFIRMED, "URBA",
                    completed.resumeStatus().name(), completed.resumeId(), completed.version(),
                    proactiveStatus, proactiveDelivered);
        } catch (ReturnRace race) {
            throw race;
        } catch (ConversationVersionConflictException race) {
            throw race(contactId, expectedVersion);
        } catch (RuntimeException failure) {
            LOGGER.warn("resume transition failed safely conversationRef={} reason={}",
                    conversation.id(), failure.getClass().getSimpleName());
            return failSafeHuman(contactId, state, SAFE_RESUME_FAILURE);
        }
    }

    private TransitionResult failSafeHuman(String contactId, ReceptionConversation expectedState,
                                           String failureCode) {
        ReceptionConversation current = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalStateException(
                        "conversation disappeared during return transition"));
        if (current.mode() == ReceptionMode.AI) {
            return transitionAlreadyUrba(current);
        }
        if (current.mode() != ReceptionMode.HUMAN) {
            throw new ReturnRace(current, current.version());
        }
        if (expectedState != null && current.version() != expectedState.version()) {
            throw new ReturnRace(current, current.version());
        }
        ReceptionConversation failed;
        try {
            failed = conversations.saveExpected(
                    current.failResume(failureCode, clock.instant()), current.version());
        } catch (ConversationVersionConflictException race) {
            ReceptionConversation reread = conversations.findByContactId(contactId).orElse(current);
            if (reread.mode() == ReceptionMode.AI) {
                return transitionAlreadyUrba(reread);
            }
            throw new ReturnRace(reread, reread.version());
        }
        return transitionHumanFailed(failed);
    }

    private ReturnRace race(String contactId, long expectedVersion) {
        Optional<ReceptionConversation> current = conversations.findByContactId(contactId);
        if (current.isEmpty()) {
            return new ReturnRace(null, expectedVersion);
        }
        return new ReturnRace(current.get(), current.get().version());
    }

    private TransitionResult transitionAlreadyUrba(ReceptionConversation conversation) {
        return new TransitionResult(Outcome.URBA_ALREADY_RETURNED, "URBA",
                conversation.resumeStatus().name(), conversation.resumeId(),
                conversation.version(), "NOT_APPLICABLE", false);
    }

    private TransitionResult transitionHumanRefused(ReceptionConversation conversation) {
        return new TransitionResult(Outcome.HUMAN_REFUSED, "HUMAN",
                conversation.resumeStatus().name(), conversation.resumeId(),
                conversation.version(), "NOT_APPLICABLE", false);
    }

    private TransitionResult transitionHumanFailed(ReceptionConversation conversation) {
        return new TransitionResult(Outcome.HUMAN_FAILED, "HUMAN",
                conversation.resumeStatus().name(), conversation.resumeId(),
                conversation.version(), "NOT_APPLICABLE", false);
    }

    private ProactiveDelivery deliverProactive(String contactId, String conversationId,
                                                String message, boolean synthetic) {
        if (message == null || message.isBlank()) {
            return new ProactiveDelivery("NOT_APPLICABLE", false);
        }
        if (synthetic) {
            return new ProactiveDelivery("SIMULATED", false);
        }
        Optional<String> address = resolveRecipient(contactId);
        if (address.isEmpty()) {
            return new ProactiveDelivery("SKIPPED_RECIPIENT_UNAVAILABLE", false);
        }
        if (address.get().startsWith("poc:")) {
            return new ProactiveDelivery("SIMULATED", false);
        }
        if (!customerWindowOpen(conversationId)) {
            return new ProactiveDelivery("SKIPPED_WINDOW_CLOSED", false);
        }
        if (whatsapp == null) {
            return new ProactiveDelivery("DELIVERY_FAILED", false);
        }
        try {
            whatsapp.sendTextMessage(address.get(), message);
            return new ProactiveDelivery("SENT", true);
        } catch (RuntimeException failure) {
            LOGGER.warn("proactive resume message delivery failed conversationRef={} reason={}",
                    conversationId, failure.getClass().getSimpleName());
            return new ProactiveDelivery("DELIVERY_FAILED", false);
        }
    }

    private void appendResumeOutbound(ReceptionConversation conversation, String resumeId,
                                      String message) {
        try {
            ReceptionMessage outbound = new ReceptionMessage(UUID.randomUUID().toString(),
                    ReceptionEventIds.outbound("resume:" + resumeId, resumeId), resumeId,
                    conversation.id(), conversation.contactId(), ReceptionMessageDirection.OUTBOUND,
                    ReceptionMessageSender.URBA, ReceptionMessageType.TEXT, message, null, null,
                    clock.instant());
            transcript.appendIfAbsent(outbound);
        } catch (RuntimeException failure) {
            LOGGER.warn("resume outbound transcript not recorded conversationRef={} reason={}",
                    conversation.id(), failure.getClass().getSimpleName());
        }
    }

    private boolean customerWindowOpen(String conversationId) {
        Instant now = clock.instant();
        return transcript.findByConversationId(conversationId).stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND
                        && message.senderType() == ReceptionMessageSender.CONTACT)
                .map(ReceptionMessage::createdAt)
                .max(Comparator.naturalOrder())
                .map(lastInbound -> now.isBefore(lastInbound.plus(CUSTOMER_SERVICE_WINDOW)))
                .orElse(false);
    }

    private boolean isSyntheticContact(String contactId) {
        return resolveRecipient(contactId).map(OperatorConversationReturnService::isSyntheticRecipient)
                .orElseGet(() -> contactId.startsWith("poc:"));
    }

    private Optional<String> resolveRecipient(String contactId) {
        if (addresses == null) {
            return contactId.startsWith("poc:") ? Optional.of(contactId) : Optional.empty();
        }
        return addresses.findAddress(contactId)
                .filter(value -> !value.isBlank())
                .or(() -> contactId.startsWith("poc:")
                        ? Optional.of(contactId) : Optional.empty());
    }

    private static boolean isSyntheticRecipient(String address) {
        return address.startsWith("poc:");
    }

    private String resolveSessionId(String contactId) {
        if (hermesSessions == null) {
            return contactId;
        }
        return hermesSessions.resolve(contactId).sessionId();
    }

    private static HermesResumeGateway trackingGateway(
            HermesResumeGateway delegate,
            AtomicReference<HermesResumeGateway.Action> providerAction) {
        return new HermesResumeGateway() {
            @Override
            public ContextSyncReceipt synchronize(String sessionId, ResumeContext context) {
                return delegate.synchronize(sessionId, context);
            }

            @Override
            public ResumeDecision decide(String sessionId, ResumeCommand command) {
                ResumeDecision decision = delegate.decide(sessionId, command);
                providerAction.set(decision == null ? null : decision.action());
                return decision;
            }
        };
    }

    private static List<HermesResumeGateway.ContextMessage> resumeMessages(
            List<ReceptionMessage> messages) {
        return java.util.stream.IntStream.range(0, messages.size()).mapToObj(index -> {
            ReceptionMessage message = messages.get(index);
            String sender = message.senderType().name();
            String role = switch (message.senderType()) {
                case CONTACT -> "user";
                case URBA -> "assistant";
                case HUMAN -> "human";
                case SYSTEM -> "system";
            };
            String content = message.text() == null ? "[Conteúdo não textual]" : message.text();
            return new HermesResumeGateway.ContextMessage(index + 1, message.eventId(), sender,
                    role, content);
        }).toList();
    }

    private static List<HermesResumeGateway.ContextFact> resumeFacts(List<CustomerFact> facts) {
        return facts.stream().map(fact -> new HermesResumeGateway.ContextFact(
                fact.type(), fact.value(), fact.confidence().name())).toList();
    }

    private static void requireCompleteContextReceipt(HermesResumeGateway.ContextSyncReceipt receipt,
                                                       HermesResumeGateway.ResumeContext context) {
        if (receipt == null || !Objects.equals(receipt.resumeId(), context.resumeId())
                || !Objects.equals(receipt.lineageId(), context.lineageId())
                || !Objects.equals(receipt.checksum(), context.checksum())
                || receipt.coveredThroughSequence() < context.watermark()
                || receipt.effectiveSessionId() == null || receipt.effectiveSessionId().isBlank()) {
            throw new IllegalStateException("resume context receipt is incomplete");
        }
    }

    private static String resumeChecksum(List<HermesResumeGateway.ContextMessage> messages) {
        try {
            List<Map<String, Object>> projection = java.util.stream.IntStream.range(0, messages.size())
                    .mapToObj(index -> {
                        HermesResumeGateway.ContextMessage message = messages.get(index);
                        Map<String, Object> value = new LinkedHashMap<>();
                        value.put("content", message.content());
                        value.put("role", message.role());
                        value.put("senderType", message.senderType());
                        value.put("sequence", message.sequence());
                        value.put("sourceMessageId", message.sourceMessageId());
                        return value;
                    }).toList();
            byte[] canonical = RESUME_JSON.writeValueAsString(projection)
                    .getBytes(StandardCharsets.UTF_8);
            return "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception failure) {
            throw new IllegalStateException("resume checksum unavailable", failure);
        }
    }

    private static Map<String, Object> resumeDirective(ReceptionConversation conversation) {
        Map<String, Object> operational = new LinkedHashMap<>();
        operational.put("commercialStage", conversation.commercialStage().name());
        operational.put("paymentStatus", conversation.paymentStatus().name());
        operational.put("selectedService", conversation.selectedService());
        operational.put("nextOperationalAction",
                conversation.paymentStatus() == PaymentStatus.CONFIRMED ? "BRIEFING" : "NONE");
        Map<String, Object> directive = new LinkedHashMap<>();
        directive.put("allowedActions", List.of("SEND_MESSAGE", "WAIT", "RETURN_TO_HUMAN"));
        directive.put("allowedNextSteps", List.of("BRIEFING", "SUPPORT", "NONE"));
        directive.put("authorityPolicy", "HUMAN_CASE_DECISIONS_OVERRIDE_CATALOG");
        directive.put("operationalState", operational);
        return directive;
    }

    private static boolean safeResumeMessage(String message) {
        if (message == null || message.isBlank() || message.length() > 2000) return false;
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        return List.of("system", "sistema", "tool", "ferramenta", "api", "database",
                        "banco de dados", "http", "https", "exception", "exceção", "retry",
                        "retentativa", "idempotency", "idempotência", "stack trace", "hermes",
                        "icp", "internal", "interno", "problema no sistema", "url")
                .stream().noneMatch(normalized::contains)
                && !normalized.matches(".*\\b(?:conversation|contact|turn|session|resume)[-_]?[a-z0-9-]+\\b.*")
                && !normalized.matches(
                        ".*\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b.*");
    }

    private static boolean provenResumeStep(ReceptionConversation conversation,
                                            HermesResumeGateway.ResumeDecision decision) {
        return conversation.paymentStatus() == PaymentStatus.CONFIRMED
                && conversation.selectedService() != null
                && decision.nextStep() != null
                && "BRIEFING".equalsIgnoreCase(decision.nextStep());
    }

    private static String transitionFor(Outcome outcome) {
        return switch (outcome) {
            case URBA_CONFIRMED, URBA_ALREADY_RETURNED -> "HUMAN->URBA";
            case HUMAN_REFUSED, HUMAN_FAILED, VERSION_CONFLICT -> "HUMAN->HUMAN";
            case UNCERTAIN -> "-";
        };
    }

    private static String resultFor(Outcome outcome) {
        return switch (outcome) {
            case URBA_CONFIRMED -> "confirmed";
            case URBA_ALREADY_RETURNED -> "already_urba";
            case HUMAN_REFUSED -> "resume_refused";
            case HUMAN_FAILED -> "resume_failed";
            case VERSION_CONFLICT -> "version_conflict";
            case UNCERTAIN -> "uncertain";
        };
    }

    private static String responseResult(Outcome outcome) {
        return resultFor(outcome);
    }

    private static String messageFor(Outcome outcome) {
        return switch (outcome) {
            case URBA_CONFIRMED -> "A Urba assumiu a conversa.";
            case URBA_ALREADY_RETURNED -> "A conversa já está com a Urba.";
            case HUMAN_REFUSED -> "A Urba não retomou a conversa. O atendimento continua em modo humano.";
            case HUMAN_FAILED -> "Não foi possível confirmar a retomada pela Urba. "
                    + "O atendimento continua em modo humano.";
            case VERSION_CONFLICT -> VERSION_CONFLICT_MESSAGE;
            case UNCERTAIN -> UNCERTAIN_MESSAGE;
        };
    }

    private ReturnResponse responseFrom(OperatorConversationReturnRecord record, boolean duplicate) {
        String proactiveStatus = record.proactiveStatus() == null
                ? "NOT_APPLICABLE" : record.proactiveStatus();
        return new ReturnResponse(record.contactId(), record.ownership(), record.resumeStatus(),
                record.resumeId(), record.resultingVersion(), duplicate,
                responseResult(record.outcome()),
                new ProactiveMessage(proactiveStatus, record.proactiveDelivered()),
                messageFor(record.outcome()));
    }

    private OperatorConversationReturnException versionConflict(ReceptionConversation conversation,
                                                               long currentVersion) {
        return new OperatorConversationReturnException(Code.VERSION_CONFLICT,
                VERSION_CONFLICT_MESSAGE, currentVersion, conversation);
    }

    private void audit(OperatorIdentity.Principal actor, String conversationRef,
                       String transition, String result, String resumeId, String proactive) {
        AUDIT.info("event=operator_conversation_return at={} action={} operatorId={} "
                        + "conversationRef={} transition={} result={} resumeId={} proactive={}",
                clock.instant(), OperatorConversationReturnRecord.ACTION_RETURN_TO_URBA,
                actor.id(), reference(conversationRef), transition, result,
                reference(resumeId), reference(proactive));
    }

    private static String reference(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private Object lockFor(String keyHash) {
        int index = (keyHash.hashCode() & 0x7fffffff) % keyLocks.length;
        return keyLocks[index];
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("idempotency digest unavailable", failure);
        }
    }

    private record TransitionResult(Outcome outcome, String ownership, String resumeStatus,
                                    String resumeId, long version, String proactiveStatus,
                                    boolean proactiveDelivered) { }

    private record ProactiveDelivery(String status, boolean delivered) { }

    private static final class ReturnRace extends RuntimeException {
        private final transient ReceptionConversation conversation;
        private final long currentVersion;

        private ReturnRace(ReceptionConversation conversation, long currentVersion) {
            super(null, null, false, false);
            this.conversation = conversation;
            this.currentVersion = currentVersion;
        }
    }

    public record ReturnResponse(String contactId, String ownership, String status, String resumeId,
                                 long version, boolean duplicate, String result,
                                 ProactiveMessage proactiveMessage, String message) { }

    public record ProactiveMessage(String status, boolean delivered) { }
}
