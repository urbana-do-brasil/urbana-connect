package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.ProviderMessageRejectedException;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperation;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperationState;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Session-authorized operator messaging over the canonical reception state.
 *
 * <p>The idempotency key is durably reserved and bound to the authenticated
 * author, contact, action and exact content before any channel call. A
 * reservation that survives a failure or restart is never resent
 * automatically: definite pre-acceptance refusals become {@code FAILED} and
 * uncertain outcomes become {@code PENDING}, which blocks new manual sends
 * until reconciliation.</p>
 */
public final class OperatorConversationMessagingService {
    public static final int MAX_USEFUL_CODE_POINTS = 8000;
    public static final int MAX_IDEMPOTENCY_KEY_CODE_POINTS = 128;
    static final String ACTION_SEND = "SEND_MESSAGE";
    private static final Logger AUDIT = LoggerFactory.getLogger(OperatorConversationMessagingService.class);
    private static final Duration CUSTOMER_SERVICE_WINDOW = Duration.ofHours(24);
    private static final Set<OperatorMessageOperationState> OPEN_STATES = Set.of(
            OperatorMessageOperationState.RESERVED,
            OperatorMessageOperationState.SENDING,
            OperatorMessageOperationState.PENDING);

    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final ChannelAddressGateway addresses;
    private final WhatsAppMessageGateway whatsapp;
    private final OperatorMessageOperationGateway operations;
    private final OperatorConversationMutationGuard mutationGuard;
    private final Clock clock;
    private final ConcurrentHashMap<String, LockEntry> contactLocks = new ConcurrentHashMap<>();

    public OperatorConversationMessagingService(ReceptionConversationGateway conversations,
                                                 ReceptionTranscriptGateway transcript,
                                                 ChannelAddressGateway addresses,
                                                 WhatsAppMessageGateway whatsapp,
                                                 OperatorMessageOperationGateway operations,
                                                 OperatorConversationMutationGuard mutationGuard,
                                                 Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.addresses = Objects.requireNonNull(addresses, "addresses");
        this.whatsapp = Objects.requireNonNull(whatsapp, "whatsapp");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.mutationGuard = Objects.requireNonNull(mutationGuard, "mutationGuard");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Compatibility constructor for isolated tests that do not wire the
     * shared durable conversation lock. Production wiring always uses the
     * {@link OperatorConversationMutationGuard} constructor.
     */
    public OperatorConversationMessagingService(ReceptionConversationGateway conversations,
                                                 ReceptionTranscriptGateway transcript,
                                                 HumanAttendanceGateway attendance,
                                                 ChannelAddressGateway addresses,
                                                 WhatsAppMessageGateway whatsapp,
                                                 OperatorMessageOperationGateway operations,
                                                 Clock clock) {
        this(conversations, transcript, addresses, whatsapp, operations,
                new OperatorConversationMutationGuard(new PassThroughConversationLock(),
                        Objects.requireNonNull(attendance, "attendance")),
                clock);
    }

    /**
     * Normalizes the Idempotency-Key by stripping outer whitespace. Returns
     * null when absent, blank or longer than 128 Unicode code points.
     */
    public static String normalizeIdempotencyKey(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > MAX_IDEMPOTENCY_KEY_CODE_POINTS) {
            return null;
        }
        return value;
    }

    /**
     * Useful text strips outer Unicode whitespace and counts Unicode code
     * points. The original text is preserved unchanged in storage and responses.
     */
    public static boolean isValidUsefulText(String text) {
        if (text == null) {
            return false;
        }
        int start = 0;
        int end = text.length();
        while (start < end) {
            int codePoint = text.codePointAt(start);
            if (!isWhitespace(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = text.codePointBefore(end);
            if (!isWhitespace(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        if (start >= end) {
            return false;
        }
        int useful = text.codePointCount(start, end);
        return useful >= 1 && useful <= MAX_USEFUL_CODE_POINTS;
    }

    private static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }

    public SendReceipt send(String contactId, String rawIdempotencyKey, String text,
                            OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        if (actor.id() == null || actor.id().isBlank()) {
            throw new IllegalArgumentException("actor id must not be blank");
        }
        String key = normalizeIdempotencyKey(rawIdempotencyKey);
        if (key == null) {
            throw new IllegalArgumentException("idempotencyKey is invalid");
        }
        if (!isValidUsefulText(text)) {
            throw new IllegalArgumentException("text is invalid");
        }
        return serialized(contactId, () -> {
            ReceptionConversation conversation = requireHumanConversation(contactId, actor, "send");
            return withActiveOwnership(conversation.id(), actor, "send", () ->
                    sendLocked(contactId, key, text, actor));
        });
    }

    private SendReceipt sendLocked(String contactId, String key, String text,
                                   OperatorIdentity.Principal actor) {
        ReceptionConversation conversation = requireHumanConversation(contactId, actor, "send");
        String eventId = ReceptionEventIds.outbound("operator-message:" + key, conversation.id());

        Optional<OperatorMessageOperation> existing = operations.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return handleExisting(existing.orElseThrow(), actor, contactId, conversation, text, eventId);
        }
        if (!operations.findOpenByConversationId(conversation.id()).isEmpty()) {
            audit(actor.id(), "send", conversation.id(), "-", "blocked_pending");
            throw new OperatorMessagingException(OperatorMessagingException.Code.MESSAGE_PENDING,
                    "Há uma mensagem pendente de confirmação. Concilie-a antes de novo envio manual.");
        }

        Recipient recipient;
        try {
            recipient = resolveRecipient(contactId);
        } catch (OperatorMessagingException failure) {
            audit(actor.id(), "send", conversation.id(), "-", "recipient_unavailable");
            throw failure;
        }
        if (!recipient.synthetic() && !customerWindowOpen(conversation.id())) {
            audit(actor.id(), "send", conversation.id(), "-", "window_closed");
            throw new OperatorMessagingException(OperatorMessagingException.Code.WINDOW_CLOSED,
                    "A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.");
        }

        Instant now = clock.instant();
        OperatorMessageOperation reservation = OperatorMessageOperation.reserved(key, actor.id(),
                contactId, conversation.id(), ACTION_SEND, digest(text), text, eventId, now);
        if (!operations.insertIfAbsent(reservation)) {
            OperatorMessageOperation winner = operations.findByIdempotencyKey(key)
                    .orElseThrow(() -> new IllegalStateException("idempotency reservation disappeared"));
            return handleExisting(winner, actor, contactId, conversation, text, eventId);
        }

        // A canonical message with the same deterministic event id means an
        // older attempt already reached history; never call the channel again.
        Optional<ReceptionMessage> prior = transcript.findByEventId(eventId);
        if (prior.isPresent()) {
            operations.transition(key, Set.of(OperatorMessageOperationState.RESERVED),
                    OperatorMessageOperationState.SENT, null, null, prior.orElseThrow().createdAt(),
                    null, clock.instant());
            audit(actor.id(), "send", conversation.id(), eventId, "duplicate");
            return new SendReceipt(contactId, eventId, "SENT", true,
                    "Mensagem já enviada.", reservation.text(), prior.orElseThrow().createdAt());
        }

        Optional<OperatorMessageOperation> sending = operations.transition(key,
                Set.of(OperatorMessageOperationState.RESERVED), OperatorMessageOperationState.SENDING,
                null, now, null, null, now);
        if (sending.isEmpty()) {
            OperatorMessageOperation current = operations.findByIdempotencyKey(key)
                    .orElseThrow(() -> new IllegalStateException("idempotency reservation disappeared"));
            return handleExisting(current, actor, contactId, conversation, text, eventId);
        }

        if (!recipient.synthetic()) {
            try {
                whatsapp.sendTextMessage(recipient.address(), text);
            } catch (RuntimeException failure) {
                Instant failedAt = clock.instant();
                if (isDefiniteRejection(failure)) {
                    operations.transition(key, Set.of(OperatorMessageOperationState.SENDING),
                            OperatorMessageOperationState.FAILED, "SEND_FAILED", null, failedAt,
                            null, failedAt);
                    audit(actor.id(), "send", conversation.id(), eventId, "failed");
                    throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_FAILED,
                            "A mensagem não foi aceita pelo canal.");
                }
                operations.transition(key, Set.of(OperatorMessageOperationState.SENDING),
                        OperatorMessageOperationState.PENDING, "SEND_PENDING", null, null,
                        null, failedAt);
                audit(actor.id(), "send", conversation.id(), eventId, "pending");
                throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                        "O envio ficou pendente de confirmação e não será repetido automaticamente. "
                                + "Concilie o resultado antes de novo envio manual.");
            }
        }

        Instant messageAt = clock.instant();
        ReceptionMessage candidate = canonicalMessage(reservation, messageAt);
        try {
            transcript.appendIfAbsent(candidate);
        } catch (RuntimeException failure) {
            Instant failedAt = clock.instant();
            operations.transition(key, Set.of(OperatorMessageOperationState.SENDING),
                    OperatorMessageOperationState.PENDING, "HISTORY_UNAVAILABLE", null, null,
                    null, failedAt);
            audit(actor.id(), "send", conversation.id(), eventId, "pending");
            throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                    "O envio ficou pendente de confirmação. Concilie o resultado antes de novo envio manual.");
        }

        ReceptionMessage stored;
        try {
            stored = transcript.findByEventId(eventId).orElse(candidate);
        } catch (RuntimeException failure) {
            Instant failedAt = clock.instant();
            operations.transition(key, Set.of(OperatorMessageOperationState.SENDING),
                    OperatorMessageOperationState.PENDING, "HISTORY_UNCONFIRMED", null, null,
                    null, failedAt);
            audit(actor.id(), "send", conversation.id(), eventId, "pending");
            throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                    "O envio ficou pendente de confirmação. Concilie o resultado antes de novo envio manual.");
        }

        Instant completedAt = clock.instant();
        Optional<OperatorMessageOperation> completed = operations.transition(key,
                Set.of(OperatorMessageOperationState.SENDING), OperatorMessageOperationState.SENT,
                null, null, stored.createdAt(), null, completedAt);
        if (completed.isEmpty()) {
            OperatorMessageOperation current = operations.findByIdempotencyKey(key)
                    .orElseThrow(() -> new IllegalStateException("idempotency reservation disappeared"));
            if (current.state() == OperatorMessageOperationState.SENT) {
                audit(actor.id(), "send", conversation.id(), eventId, "ok");
                return new SendReceipt(contactId, eventId, "SENT", false, "Mensagem enviada.",
                        stored.text(), stored.createdAt());
            }
            audit(actor.id(), "send", conversation.id(), eventId, "pending");
            throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                    "O envio ficou pendente de confirmação. Concilie o resultado antes de novo envio manual.");
        }

        audit(actor.id(), "send", conversation.id(), eventId, "ok");
        return new SendReceipt(contactId, eventId, "SENT", false, "Mensagem enviada.",
                stored.text(), stored.createdAt());
    }

    private SendReceipt handleExisting(OperatorMessageOperation operation,
                                       OperatorIdentity.Principal actor,
                                       String contactId,
                                       ReceptionConversation conversation,
                                       String text,
                                       String eventId) {
        if (!operation.actorId().equals(actor.id())
                || !operation.contactId().equals(contactId)
                || !operation.conversationId().equals(conversation.id())
                || !ACTION_SEND.equals(operation.action())
                || !operation.eventId().equals(eventId)
                || !operation.contentDigest().equals(digest(text))
                || !operation.text().equals(text)) {
            audit(actor.id(), "send", conversation.id(), operation.eventId(), "idempotency_conflict");
            throw new OperatorMessagingException(OperatorMessagingException.Code.IDEMPOTENCY_CONFLICT,
                    "A chave de idempotência já foi utilizada com outro conteúdo ou operação.");
        }
        if (operation.state() == OperatorMessageOperationState.SENT) {
            ReceptionMessage canonical = ensureCanonicalMessage(operation);
            audit(actor.id(), "send", conversation.id(), operation.eventId(), "duplicate");
            return new SendReceipt(contactId, operation.eventId(), "SENT", true,
                    "Mensagem já enviada.", operation.text(), canonical.createdAt());
        }
        if (operation.state() == OperatorMessageOperationState.FAILED) {
            audit(actor.id(), "send", conversation.id(), operation.eventId(), "failed");
            throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_FAILED,
                    "A mensagem não foi aceita pelo canal.");
        }
        Optional<ReceptionMessage> canonical = transcript.findByEventId(operation.eventId());
        if (canonical.isPresent()) {
            Instant now = clock.instant();
            operations.transition(operation.idempotencyKey(), OPEN_STATES,
                    OperatorMessageOperationState.SENT, null, null,
                    canonical.orElseThrow().createdAt(), null, now);
            audit(actor.id(), "send", conversation.id(), operation.eventId(), "duplicate");
            return new SendReceipt(contactId, operation.eventId(), "SENT", true,
                    "Mensagem já enviada.", operation.text(), canonical.orElseThrow().createdAt());
        }
        audit(actor.id(), "send", conversation.id(), operation.eventId(), "pending");
        throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                "O envio ficou pendente de confirmação e não será repetido automaticamente. "
                        + "Concilie o resultado antes de novo envio manual.");
    }

    public SendReceipt reconcile(String contactId, String rawIdempotencyKey,
                                 ReconciliationOutcome outcome,
                                 OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(outcome, "outcome");
        String key = normalizeIdempotencyKey(rawIdempotencyKey);
        if (key == null) {
            throw new IllegalArgumentException("idempotencyKey is invalid");
        }
        return serialized(contactId, () -> {
            ReceptionConversation conversation = requireHumanConversation(contactId, actor, "reconcile");
            return withActiveOwnership(conversation.id(), actor, "reconcile", () ->
                    reconcileLocked(contactId, key, outcome, actor));
        });
    }

    private SendReceipt reconcileLocked(String contactId, String key, ReconciliationOutcome outcome,
                                        OperatorIdentity.Principal actor) {
        ReceptionConversation conversation = requireHumanConversation(contactId, actor, "reconcile");
        Optional<OperatorMessageOperation> found = operations.findByIdempotencyKey(key);
        if (found.isEmpty()) {
            audit(actor.id(), "reconcile", conversation.id(), "-", "message_not_found");
            throw new OperatorMessagingException(OperatorMessagingException.Code.MESSAGE_NOT_FOUND,
                    "Operação de mensagem não encontrada.");
        }
        OperatorMessageOperation operation = found.orElseThrow();
        if (!operation.actorId().equals(actor.id())
                || !operation.contactId().equals(contactId)
                || !operation.conversationId().equals(conversation.id())
                || !ACTION_SEND.equals(operation.action())) {
            audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "idempotency_conflict");
            throw new OperatorMessagingException(OperatorMessagingException.Code.IDEMPOTENCY_CONFLICT,
                    "A chave de idempotência pertence a outra operação.");
        }
        if (operation.state() == OperatorMessageOperationState.SENT) {
            if (outcome != ReconciliationOutcome.SENT) {
                audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "already_resolved");
                throw new OperatorMessagingException(OperatorMessagingException.Code.ALREADY_RESOLVED,
                        "A operação já foi confirmada como enviada.");
            }
            ReceptionMessage canonical = ensureCanonicalMessage(operation);
            audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "duplicate");
            return new SendReceipt(contactId, operation.eventId(), "SENT", true,
                    "Envio já confirmado.", operation.text(), canonical.createdAt());
        }
        if (operation.state() == OperatorMessageOperationState.FAILED) {
            if (outcome != ReconciliationOutcome.FAILED) {
                audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "already_resolved");
                throw new OperatorMessagingException(OperatorMessagingException.Code.ALREADY_RESOLVED,
                        "A operação já foi registrada como não enviada.");
            }
            audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "duplicate");
            return new SendReceipt(contactId, operation.eventId(), "FAILED", true,
                    "Falha já registrada.", null, null);
        }
        Instant now = clock.instant();
        if (outcome == ReconciliationOutcome.SENT) {
            ReceptionMessage candidate = canonicalMessage(operation, now);
            try {
                transcript.appendIfAbsent(candidate);
            } catch (RuntimeException failure) {
                audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "pending");
                throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                        "Não foi possível registrar a confirmação no histórico agora.");
            }
            ReceptionMessage stored;
            try {
                stored = transcript.findByEventId(operation.eventId()).orElse(candidate);
            } catch (RuntimeException failure) {
                audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "pending");
                throw new OperatorMessagingException(OperatorMessagingException.Code.SEND_PENDING,
                        "Não foi possível confirmar o histórico agora.");
            }
            Optional<OperatorMessageOperation> updated = operations.transition(key, OPEN_STATES,
                    OperatorMessageOperationState.SENT, null, null, stored.createdAt(), now, now);
            if (updated.isEmpty()) {
                return reloadAfterConcurrentReconcile(operation, actor, conversation, outcome);
            }
            audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "reconciled_sent");
            return new SendReceipt(contactId, operation.eventId(), "SENT", false,
                    "Envio confirmado na conciliação.", operation.text(), stored.createdAt());
        }
        Optional<OperatorMessageOperation> updated = operations.transition(key, OPEN_STATES,
                OperatorMessageOperationState.FAILED, "RECONCILED_NOT_SENT", null, now, now, now);
        if (updated.isEmpty()) {
            return reloadAfterConcurrentReconcile(operation, actor, conversation, outcome);
        }
        audit(actor.id(), "reconcile", conversation.id(), operation.eventId(), "reconciled_failed");
        return new SendReceipt(contactId, operation.eventId(), "FAILED", false,
                "Falha confirmada na conciliação; novo envio manual permitido.", null, null);
    }

    private SendReceipt reloadAfterConcurrentReconcile(OperatorMessageOperation operation,
                                                       OperatorIdentity.Principal actor,
                                                       ReceptionConversation conversation,
                                                       ReconciliationOutcome outcome) {
        OperatorMessageOperation current = operations.findByIdempotencyKey(operation.idempotencyKey())
                .orElseThrow(() -> new IllegalStateException("idempotency reservation disappeared"));
        if (current.state() == OperatorMessageOperationState.SENT
                && outcome == ReconciliationOutcome.SENT) {
            ReceptionMessage canonical = ensureCanonicalMessage(current);
            audit(actor.id(), "reconcile", conversation.id(), current.eventId(), "duplicate");
            return new SendReceipt(current.contactId(), current.eventId(), "SENT", true,
                    "Envio já confirmado.", current.text(), canonical.createdAt());
        }
        if (current.state() == OperatorMessageOperationState.FAILED
                && outcome == ReconciliationOutcome.FAILED) {
            audit(actor.id(), "reconcile", conversation.id(), current.eventId(), "duplicate");
            return new SendReceipt(current.contactId(), current.eventId(), "FAILED", true,
                    "Falha já registrada.", null, null);
        }
        audit(actor.id(), "reconcile", conversation.id(), current.eventId(), "already_resolved");
        throw new OperatorMessagingException(OperatorMessagingException.Code.ALREADY_RESOLVED,
                "A operação já foi resolvida com outro resultado.");
    }

    private ReceptionMessage ensureCanonicalMessage(OperatorMessageOperation operation) {
        Optional<ReceptionMessage> existing = transcript.findByEventId(operation.eventId());
        if (existing.isPresent()) {
            return existing.orElseThrow();
        }
        ReceptionMessage candidate = canonicalMessage(operation, clock.instant());
        transcript.appendIfAbsent(candidate);
        return transcript.findByEventId(operation.eventId()).orElse(candidate);
    }

    private ReceptionConversation requireHumanConversation(String contactId,
                                                            OperatorIdentity.Principal actor,
                                                            String action) {
        Optional<ReceptionConversation> found;
        try {
            found = conversations.findByContactId(contactId);
        } catch (RuntimeException failure) {
            audit(actor.id(), action, "-", "-", "error");
            throw failure;
        }
        if (found.isEmpty()) {
            audit(actor.id(), action, "-", "-", "not_found");
            throw new OperatorMessagingException(OperatorMessagingException.Code.NOT_FOUND,
                    "Conversa não encontrada.");
        }
        ReceptionConversation conversation = found.orElseThrow();
        if (conversation.mode() != ReceptionMode.HUMAN) {
            audit(actor.id(), action, conversation.id(), "-", "not_human");
            throw new OperatorMessagingException(OperatorMessagingException.Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        return conversation;
    }

    private <T> T withActiveOwnership(String conversationId,
                                      OperatorIdentity.Principal actor,
                                      String action,
                                      Supplier<T> operation) {
        try {
            return mutationGuard.withActiveOwnership(conversationId, actor.id(), operation);
        } catch (OperatorPanelException failure) {
            if (failure.code() == OperatorPanelException.Code.NOT_ASSUMED) {
                audit(actor.id(), action, conversationId, "-", "not_assumed");
                throw new OperatorMessagingException(OperatorMessagingException.Code.NOT_ASSUMED,
                        "Assuma a conversa antes de responder.");
            }
            if (failure.code() == OperatorPanelException.Code.ALREADY_ASSUMED) {
                audit(actor.id(), action, conversationId, "-", "already_assumed");
                throw new OperatorMessagingException(OperatorMessagingException.Code.ALREADY_ASSUMED,
                        "A conversa está em atendimento por outra pessoa.");
            }
            throw failure;
        } catch (OperatorConversationLock.BusyException busy) {
            audit(actor.id(), action, conversationId, "-", "busy");
            throw new OperatorMessagingException(OperatorMessagingException.Code.CONVERSATION_BUSY,
                    "A conversa está sendo alterada por outra operação. Tente novamente.");
        }
    }

    private Recipient resolveRecipient(String contactId) {
        Optional<String> resolved = addresses.findAddress(contactId)
                .filter(value -> !value.isBlank())
                .or(() -> contactId.startsWith("poc:") ? Optional.of(contactId) : Optional.empty());
        String address = resolved.orElseThrow(() -> new OperatorMessagingException(
                OperatorMessagingException.Code.RECIPIENT_UNAVAILABLE,
                "O destinatário desta conversa não está disponível."));
        return new Recipient(address, address.startsWith("poc:"));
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

    private ReceptionMessage canonicalMessage(OperatorMessageOperation operation, Instant createdAt) {
        return new ReceptionMessage(UUID.randomUUID().toString(), operation.eventId(),
                "operator:" + operation.idempotencyKey(), operation.conversationId(),
                operation.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.HUMAN, ReceptionMessageType.TEXT, operation.text(),
                null, null, createdAt);
    }

    private static boolean isDefiniteRejection(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof ProviderMessageRejectedException
                    || current instanceof IllegalArgumentException) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String digest(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private void audit(String actorId, String action, String conversationRef,
                       String eventRef, String result) {
        AUDIT.info("event=operator_message at={} action={} operatorId={} conversationRef={} "
                        + "eventRef={} result={}",
                clock.instant(), action, actorId,
                conversationRef == null || conversationRef.isBlank() ? "-" : conversationRef,
                eventRef == null || eventRef.isBlank() ? "-" : eventRef, result);
    }

    private <T> T serialized(String contactId, Supplier<T> action) {
        LockEntry entry = acquire(contactId);
        try {
            return action.get();
        } finally {
            release(contactId, entry);
        }
    }

    private LockEntry acquire(String contactId) {
        LockEntry entry = contactLocks.compute(contactId, (ignored, current) -> {
            LockEntry retained = current == null ? new LockEntry() : current;
            retained.references++;
            return retained;
        });
        entry.lock.lock();
        return entry;
    }

    private void release(String contactId, LockEntry entry) {
        entry.lock.unlock();
        contactLocks.computeIfPresent(contactId, (ignored, current) -> {
            if (current != entry) {
                return current;
            }
            current.references--;
            return current.references == 0 ? null : current;
        });
    }

    public enum ReconciliationOutcome {
        SENT,
        FAILED
    }

    public record SendReceipt(String contactId, String eventId, String status, boolean duplicate,
                              String message, String text, Instant sentAt) { }

    private record Recipient(String address, boolean synthetic) { }

    private static final class PassThroughConversationLock implements OperatorConversationLock {
        @Override
        public <T> T withLock(String conversationId, Supplier<T> action) {
            return action.get();
        }
    }

    private static final class LockEntry {
        private final ReentrantLock lock = new ReentrantLock();
        private int references;
    }
}
