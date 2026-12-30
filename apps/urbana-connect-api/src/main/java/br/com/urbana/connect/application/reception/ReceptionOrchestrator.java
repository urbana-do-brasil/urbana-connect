package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException;
import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.payment.BriefingLinkDeliveryService;
import br.com.urbana.connect.application.payment.BriefingLinkRequestDetector;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffLookup;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffService;
import br.com.urbana.connect.application.scheduling.SchedulingQueryDetector;
import br.com.urbana.connect.application.scheduling.SchedulingQueryResponder;
import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.funds.AiFundsHandoff;
import br.com.urbana.connect.domain.reception.model.AgentNextAction;
import br.com.urbana.connect.domain.reception.model.AgentOutput;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.HumanHandoffIds;
import br.com.urbana.connect.domain.reception.model.HumanHandoffNotification;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.model.ReceptionTurnStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocation;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocationStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.DomainToolInvocationGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanHandoffNotificationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import br.com.urbana.connect.infrastructure.hermes.HermesAgentOutputParser;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.text.Normalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Canonical ingress orchestration. Hermes owns the dialogue and invokes the
 * allowlisted tools; this class only persists, leases, parses and reconciles
 * the resulting turn against Urbana's deterministic state.
 */
public final class ReceptionOrchestrator {
    private static final String OUTBOUND_EVENT_SUFFIX = ":outbound";
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceptionOrchestrator.class);
    private static final int RESUME_CONTRACT_VERSION = 1;
    private static final String SAFE_RESUME_FAILURE = "RESUME_UNAVAILABLE";
    private static final String SAFE_PAYMENT_CHECKPOINT_MESSAGE =
            "Para continuar com segurança, preciso aguardar a confirmação do pagamento pela arquiteta.";
    private static final String SAFE_PAYMENT_PREPARATION_MESSAGE =
            "Para continuar, escolha uma forma de pagamento: PIX ou cartão de crédito.";
    private static final String SAFE_FISCAL_FORM_SENT_MESSAGE =
            "Enviei o link e o código de confirmação dos dados fiscais em mensagens separadas acima. Preencha o formulário privado para continuarmos com o pagamento.";
    private static final String SAFE_PAYMENT_PROOF_MESSAGE =
            "O pagamento está preparado. No link da POC, que é uma simulação, considere 1 serviço para cada ambiente contratado. Depois do pagamento, envie o comprovante por aqui.";
    private static final String BRIEFING_LINK_REISSUED_REDACTED =
            "Reenviei o link da ficha do ambiente (briefing) nesta conversa. O acesso continua exigindo a confirmação pelo WhatsApp desta contratação.";
    private static final String SAFE_PAYMENT_PROOF_HANDOFF_MESSAGE =
            StatefulDomainToolService.PAYMENT_PROOF_HANDOFF_ACK;
    private static final String SAFE_PAYMENT_PROVIDER_MESSAGE =
            "O Pix já foi gerado. A confirmação é automática; a ficha do ambiente (briefing) será liberada após o pagamento integral da cobrança.";
    private static final String SAFE_COMMERCIAL_RECOVERY_MESSAGE =
            "Não consigo confirmar essa etapa com segurança. Posso te orientar sobre o próximo passo?";
    private static final ObjectMapper RESUME_JSON = new ObjectMapper()
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    private static final String FAILED_RETRYABLE = "FAILED_RETRYABLE";
    private static final String AI_FUNDS_RESUME_FAILURE = "AI_FUNDS_EXHAUSTED";
    private static final Duration DEFAULT_DELAY_THRESHOLD = Duration.ofSeconds(5);
    private final HermesSessionService hermes;
    private final ReceptionConversationGateway conversations;
    private final CustomerFactGateway facts;
    private final ReceptionTranscriptGateway transcript;
    private final ReceptionTurnGateway turns;
    private final CommercialPolicyService policy;
    private final ReceptionTurnCoordinator coordinator;
    private final ActiveTurnLeaseService leases;
    private final DomainToolInvocationGateway invocations;
    private final HermesAgentOutputParser parser;
    private final ReturningCustomerService returningCustomers;
    private final Clock clock;
    private final ReceptionMetrics metrics;
    private final NonProspectPolicy nonProspectPolicy;
    private final Duration delayThreshold;
    private TermsAcceptanceUseCase termsAcceptance;
    private HumanHandoffNotificationGateway handoffNotifications;
    private HandoffConfirmationGateway handoffConfirmations = new InMemoryHandoffConfirmationGateway();
    private AiFundsGate aiFunds;
    private NoticePreferenceService noticePreferences;
    private BriefingLinkDeliveryService briefingLinks;
    private SchedulingHandoffLookup schedulingHandoffs;
    private ContractingOrderGateway contractingOrders;
    private PrivateLinkDelivery privateLinks;
    private final Map<String, NonProspectPolicy.State> nonProspectStates = new ConcurrentHashMap<>();
    private final Map<String, LongAdder> hermesChatCallsByContact = new ConcurrentHashMap<>();

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 DomainToolInvocationGateway invocations,
                                 Clock clock) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator, leases,
                invocations, clock, new ReceptionMetrics(), null);
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 DomainToolInvocationGateway invocations,
                                 Clock clock,
                                 ReceptionMetrics metrics) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator, leases,
                invocations, clock, metrics, null);
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 DomainToolInvocationGateway invocations,
                                 Clock clock,
                                 ReceptionMetrics metrics,
                                 ReturningCustomerService returningCustomers) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator, leases,
                invocations, clock, metrics, returningCustomers, new NonProspectPolicy());
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 DomainToolInvocationGateway invocations,
                                 Clock clock,
                                 ReceptionMetrics metrics,
                                 ReturningCustomerService returningCustomers,
                                 NonProspectPolicy nonProspectPolicy) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator, leases,
                invocations, clock, metrics, returningCustomers, nonProspectPolicy,
                DEFAULT_DELAY_THRESHOLD);
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 DomainToolInvocationGateway invocations,
                                 Clock clock,
                                 ReceptionMetrics metrics,
                                 ReturningCustomerService returningCustomers,
                                 NonProspectPolicy nonProspectPolicy,
                                 Duration delayThreshold) {
        this.hermes = Objects.requireNonNull(hermes, "hermes");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.facts = Objects.requireNonNull(facts, "facts");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.turns = Objects.requireNonNull(turns, "turns");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.leases = leases;
        this.invocations = invocations;
        this.parser = new HermesAgentOutputParser();
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.metrics = metrics == null ? new ReceptionMetrics() : metrics;
        this.returningCustomers = returningCustomers == null
                ? new ReturningCustomerService(facts, policy, this.clock) : returningCustomers;
        this.nonProspectPolicy = Objects.requireNonNull(nonProspectPolicy, "nonProspectPolicy");
        if (delayThreshold == null || delayThreshold.isZero() || delayThreshold.isNegative()) {
            throw new IllegalArgumentException("delay threshold must be positive");
        }
        this.delayThreshold = delayThreshold;
    }

    /** Optional additive wiring preserves existing test constructors. */
    public void setTermsAcceptanceUseCase(TermsAcceptanceUseCase termsAcceptance) {
        this.termsAcceptance = termsAcceptance;
    }

    /** Optional additive wiring keeps notice consent outside the commercial policy. */
    public void setNoticePreferenceService(NoticePreferenceService noticePreferences) {
        this.noticePreferences = noticePreferences;
    }

    /** Optional additive wiring for a reactive, non-billed briefing locator reissue. */
    public void setBriefingLinkDeliveryService(BriefingLinkDeliveryService briefingLinks) {
        this.briefingLinks = briefingLinks;
    }

    /** Optional additive read-only lookup for durable scheduling state. */
    public void setSchedulingHandoffLookup(SchedulingHandoffLookup schedulingHandoffs) {
        this.schedulingHandoffs = schedulingHandoffs;
    }

    /** Optional additive read used to keep chat queries inside the current purchase. */
    public void setContractingOrderGateway(ContractingOrderGateway contractingOrders) {
        this.contractingOrders = contractingOrders;
    }

    public void setPrivateLinkDelivery(PrivateLinkDelivery privateLinks) {
        this.privateLinks = privateLinks;
    }

    /** Optional additive wiring keeps handoff e-mail out of the domain policy. */
    public void setHumanHandoffNotificationGateway(HumanHandoffNotificationGateway handoffNotifications) {
        this.handoffNotifications = handoffNotifications;
    }

    /** Durable delivery state for the single customer-facing handoff confirmation. */
    public void setHandoffConfirmationGateway(HandoffConfirmationGateway handoffConfirmations) {
        if (handoffConfirmations != null) {
            this.handoffConfirmations = handoffConfirmations;
        }
    }

    /**
     * Returns the deterministic customer confirmation once the queue owns the
     * conversation. A transcript record is not proof of delivery, so a failed
     * channel attempt stays pending and a delivered confirmation never repeats.
     * Missing balance handoffs intentionally keep the customer silent (#80).
     */
    public Optional<HandoffConfirmation> pendingHandoffConfirmation(String contactId) {
        require(contactId, "contactId");
        return coordinator.serialize(contactId, () -> pendingConfirmationId(contactId)
                .flatMap(handoffConfirmations::findById)
                .filter(confirmation -> !confirmation.delivered()));
    }

    /**
     * Atomically reserves the single pending confirmation before the channel
     * call. Only the sender that wins this conditional update may send; other
     * webhooks see an empty result instead of duplicating the message.
     */
    public Optional<HandoffConfirmation> claimHandoffConfirmation(String contactId) {
        require(contactId, "contactId");
        return coordinator.serialize(contactId, () -> pendingConfirmationId(contactId)
                .flatMap(id -> handoffConfirmations.claimIfPending(id, clock.instant())));
    }

    private Optional<String> pendingConfirmationId(String contactId) {
        ReceptionConversation current = conversations.findByContactId(contactId).orElse(null);
        if (current == null || current.mode() != ReceptionMode.HUMAN
                || AiFundsHandoff.isQueued(current)) {
            return Optional.empty();
        }
        return Optional.of(StatefulDomainToolService.handoffAckEventId(current));
    }

    /**
     * Creates the single confirmation only at the transition that accepts a
     * new handoff. Conversations that were already human before this path
     * existed, or that entered human mode for another reason, stay silent.
     * The message kind comes from the accepted event, never from free text in
     * the handoff reason.
     */
    void ensureHandoffConfirmation(ReceptionConversation conversation) {
        ensureHandoffConfirmation(conversation, StatefulDomainToolService.HUMAN_HANDOFF_ACK);
    }

    void ensureHandoffConfirmation(ReceptionConversation conversation, String text) {
        if (conversation == null || conversation.mode() != ReceptionMode.HUMAN
                || AiFundsHandoff.isQueued(conversation)) {
            return;
        }
        String id = StatefulDomainToolService.handoffAckEventId(conversation);
        handoffConfirmations.createIfAbsent(
                HandoffConfirmation.pending(id, StatefulDomainToolService.handoffId(conversation),
                        conversation.id(), conversation.contactId(), text, clock.instant()));
    }

    public void markHandoffConfirmationSent(HandoffConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        coordinator.serialize(confirmation.contactId(), () -> {
            handoffConfirmations.markSentIfClaimed(confirmation.id(), clock.instant())
                    .orElseThrow(() -> new IllegalStateException(
                            "handoff confirmation was not claimed for delivery"));
            return null;
        });
    }

    public void markHandoffConfirmationFailed(HandoffConfirmation confirmation, RuntimeException failure) {
        Objects.requireNonNull(confirmation, "confirmation");
        coordinator.serialize(confirmation.contactId(), () -> {
            handoffConfirmations.markAttemptFailedIfClaimed(confirmation.id(), clock.instant());
            return null;
        });
        LOGGER.warn("handoff_confirmation_delivery_failed contact={} reason={}",
                confirmation.contactId(), failure == null ? "UNKNOWN" : failure.getClass().getSimpleName());
    }

    /** Optional additive wiring keeps the default-off balance gate out of legacy constructors. */
    public void setAiFundsGate(AiFundsGate aiFunds) {
        this.aiFunds = aiFunds;
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 ActiveTurnLeaseService leases,
                                 Clock clock) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator,
                leases, null, clock);
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator,
                                 Clock clock) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator,
                null, null, clock);
    }

    public ReceptionOrchestrator(HermesSessionService hermes,
                                 ReceptionConversationGateway conversations,
                                 CustomerFactGateway facts,
                                 ReceptionTranscriptGateway transcript,
                                 ReceptionTurnGateway turns,
                                 CommercialPolicyService policy,
                                 ReceptionTurnCoordinator coordinator) {
        this(hermes, conversations, facts, transcript, turns, policy, coordinator,
                null, null, Clock.systemUTC());
    }

    public TurnReceipt process(InboundConversationEvent event) {
        Objects.requireNonNull(event, "event");
        return processBatch(List.of(event));
    }

    /**
     * Checks the durable transcript before a synthetic event enters the
     * batching queue. Retryable or incomplete persisted turns remain eligible
     * for recovery; only finalized turns are returned as duplicates.
     */
    public Optional<TurnReceipt> duplicateReceiptIfFinalized(InboundConversationEvent event) {
        Objects.requireNonNull(event, "event");
        return coordinator.serialize(event.contactId(), () -> {
            Optional<ReceptionMessage> existing = transcript.findByEventId(event.eventId());
            if (existing.isEmpty()) {
                return Optional.empty();
            }
            ReceptionMessage inbound = existing.orElseThrow();
            if (!inbound.contactId().equals(event.contactId())) {
                throw new IllegalArgumentException("eventId is already bound to another contact");
            }
            Optional<ReceptionTurn> prior = turns.findByInboundMessageId(inbound.id());
            if (prior.isEmpty() || prior.get().isActiveOrUncertain() || isRetryableTurn(prior.get())) {
                return Optional.empty();
            }
            return Optional.of(duplicateReceipt(event, inbound));
        });
    }

    /** Processes one released POC batch as a single conversational turn. */
    public TurnReceipt processBatch(List<InboundConversationEvent> events) {
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("at least one inbound event is required");
        }
        List<InboundConversationEvent> submitted = List.copyOf(events);
        String contactId = submitted.getFirst().contactId();
        if (submitted.stream().anyMatch(event -> !contactId.equals(event.contactId()))) {
            throw new IllegalArgumentException("a batch cannot contain multiple contacts");
        }
        List<InboundConversationEvent> batch = deduplicateEvents(submitted);
        return coordinator.serialize(contactId, () -> processBatchUnderLock(batch));
    }

    private TurnReceipt processBatchUnderLock(List<InboundConversationEvent> events) {
        List<InboundConversationEvent> newEvents = new ArrayList<>();
        ReceptionMessage existingMessage = null;
        for (InboundConversationEvent event : events) {
            Optional<ReceptionMessage> duplicate = transcript.findByEventId(event.eventId());
            if (duplicate.isEmpty()) {
                newEvents.add(event);
                continue;
            }
            if (!duplicate.get().contactId().equals(event.contactId())) {
                throw new IllegalArgumentException("eventId is already bound to another contact");
            }
            existingMessage = duplicate.get();
            if (events.size() == 1) {
                Optional<ReceptionTurn> prior = turns.findByInboundMessageId(existingMessage.id());
                if (prior.filter(this::isRetryableTurn).isPresent()) {
                    return retry(event, existingMessage, prior.orElseThrow());
                }
                if (prior.filter(ReceptionTurn::isActiveOrUncertain).isPresent()) {
                    return inProgressReceipt(event, prior.orElseThrow());
                }
                if (prior.isEmpty()) {
                    return recoverPersistedInbound(event, existingMessage);
                }
                return duplicateReceipt(event, existingMessage);
            }
        }
        if (newEvents.isEmpty()) {
            return duplicateReceipt(events.getLast(), Objects.requireNonNull(existingMessage, "existingMessage"));
        }
        return processNew(newEvents);
    }

    /** Backend/operator-only checkpoint; no Hermes tool or model input can call it. */
    public TurnReceipt approvePaymentProof(String contactId) {
        require(contactId, "contactId");
        return coordinator.serialize(contactId, () -> {
            ReceptionConversation conversation = conversations.findByContactId(contactId)
                    .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
            ReceptionConversation approved = policy.approvePaymentProof(conversation, clock.instant());
            conversations.save(approved);
            String eventId = "approval:" + contactId + ":" + approved.id();
            // The operator action is replayed by contact and conversation,
            // never by a process-local random correlation id.
            String correlationId = eventId;
            if (approved.mode() == ReceptionMode.HUMAN) {
                appendHumanDecision(approved, eventId, correlationId,
                        "Pagamento confirmado pela arquiteta.");
                return new TurnReceipt(eventId, correlationId, TurnStatus.BLOCKED_BY_HUMAN, null, null);
            }
            AgentOutput output = new AgentOutput(policy.briefingFor(approved), AgentNextAction.NONE);
            appendOutbound(approved, eventId, correlationId, output.message());
            return new TurnReceipt(eventId, correlationId, TurnStatus.COMPLETED, output, null);
        });
    }

    /** Records an operator-authored HUMAN message; actor identity is backend-owned. */
    public HumanMessageReceipt recordHumanMessage(String contactId, String idempotencyKey, String text,
                                                  Instant occurredAt) {
        require(contactId, "contactId");
        require(idempotencyKey, "idempotencyKey");
        require(text, "text");
        Instant at = occurredAt == null ? clock.instant() : occurredAt;
        return coordinator.serialize(contactId, () -> {
            ReceptionConversation conversation = conversations.findByContactId(contactId)
                    .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
            if (conversation.mode() != ReceptionMode.HUMAN) {
                return new HumanMessageReceipt(idempotencyKey, "REJECTED", false,
                        "A conversa está sob responsabilidade da Urba.");
            }
            String eventId = ReceptionEventIds.outbound("human-message:" + idempotencyKey, conversation.id());
            Optional<ReceptionMessage> existing = transcript.findByEventId(eventId);
            if (existing.isPresent()) {
                return new HumanMessageReceipt(eventId, "RECORDED", true, "Mensagem humana registrada.");
            }
            ReceptionMessage message = new ReceptionMessage(UUID.randomUUID().toString(), eventId,
                    "operator:" + idempotencyKey, conversation.id(), contactId,
                    ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                    ReceptionMessageType.TEXT, text.trim(), null, null, at);
            transcript.appendIfAbsent(message);
            return new HumanMessageReceipt(eventId, "RECORDED", false, "Mensagem humana registrada.");
        });
    }

    /** Runs the PEE-103 transition while HUMAN remains authoritative until both calls succeed. */
    public ResumeReceipt returnToUrba(String contactId, String idempotencyKey, long expectedVersion,
                                      HermesResumeGateway resumeGateway) {
        require(contactId, "contactId");
        require(idempotencyKey, "idempotencyKey");
        return coordinator.serialize(contactId,
                () -> returnToUrbaUnderLock(contactId, idempotencyKey, expectedVersion, resumeGateway));
    }

    private ResumeReceipt returnToUrbaUnderLock(String contactId, String idempotencyKey,
                                                long expectedVersion, HermesResumeGateway resumeGateway) {
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
        if (conversation.mode() != ReceptionMode.HUMAN) {
            return new ResumeReceipt(conversation.resumeId(), ResumeStatus.COMPLETED, "URBA", null,
                    true, "A conversa já está sob responsabilidade da Urba.");
        }
        if (expectedVersion >= 0 && expectedVersion != conversation.version()) {
            return new ResumeReceipt(conversation.resumeId(), conversation.resumeStatus(), "HUMAN", null,
                    false, "A conversa mudou; atualize o estado antes de tentar novamente.");
        }
        if (conversation.resumeIdempotencyKey() != null
                && conversation.resumeIdempotencyKey().equals(idempotencyKey)) {
            if (conversation.resumeStatus() == ResumeStatus.FAILED_SAFE
                    || conversation.resumeStatus() == ResumeStatus.RETURNED_TO_HUMAN) {
                return new ResumeReceipt(conversation.resumeId(), conversation.resumeStatus(), "HUMAN", null,
                        true, "A retomada permanece aguardando a arquiteta.");
            }
            if (conversation.resumeStatus() == ResumeStatus.SYNCHRONIZING
                    || conversation.resumeStatus() == ResumeStatus.DECIDING) {
                return new ResumeReceipt(conversation.resumeId(), conversation.resumeStatus(), "HUMAN", null,
                        true, "A retomada está em andamento.");
            }
        }
        if (conversation.resumeStatus() == ResumeStatus.SYNCHRONIZING
                || conversation.resumeStatus() == ResumeStatus.DECIDING) {
            return new ResumeReceipt(conversation.resumeId(), conversation.resumeStatus(), "HUMAN", null,
                    true, "A retomada está em andamento.");
        }
        if (resumeGateway == null) {
            ReceptionConversation failed = conversations.saveExpected(
                    conversation.failResume(SAFE_RESUME_FAILURE, clock.instant()), conversation.version());
            return new ResumeReceipt(failed.resumeId(), failed.resumeStatus(), "HUMAN", null,
                    false, "A conversa permanece com a arquiteta.");
        }
        if (!paidInferenceAllowed()) {
            ReceptionConversation failed = conversations.saveExpected(
                    conversation.failResume(AI_FUNDS_RESUME_FAILURE, clock.instant()), conversation.version());
            return new ResumeReceipt(failed.resumeId(), failed.resumeStatus(), "HUMAN", null,
                    false, "A conversa permanece com a arquiteta.");
        }

        List<ReceptionMessage> messages = transcript.findByConversationId(conversation.id()).stream()
                .sorted(Comparator.comparing(ReceptionMessage::createdAt).thenComparing(ReceptionMessage::eventId))
                .toList();
        Instant snapshotAt = clock.instant();
        List<CustomerFact> currentFacts = facts.findCurrentByContactId(contactId, snapshotAt).stream()
                .filter(fact -> fact.isCurrentAt(snapshotAt))
                .toList();
        String resumeId = UUID.nameUUIDFromBytes((conversation.id() + ":" + idempotencyKey)
                .getBytes(StandardCharsets.UTF_8)).toString();
        List<HermesResumeGateway.ContextMessage> typedMessages = resumeMessages(messages);
        String checksum = resumeChecksum(typedMessages);
        long ownershipVersion = conversation.version();
        ReceptionConversation synchronizing = conversations.saveExpected(conversation.beginResume(
                resumeId, idempotencyKey, checksum, messages.size(), snapshotAt), ownershipVersion);
        ReceptionConversation state = synchronizing;
        try {
            HermesSessionService.SessionResolution session = hermes.resolve(contactId);
            HermesResumeGateway.ResumeContext context = new HermesResumeGateway.ResumeContext(
                    RESUME_CONTRACT_VERSION, resumeId, conversation.id(), "sync:" + idempotencyKey,
                    "FULL", synchronizing.version(), messages.size(), checksum,
                    typedMessages, resumeFacts(currentFacts));
            HermesResumeGateway.ContextSyncReceipt receipt = resumeGateway.synchronize(session.sessionId(), context);
            requireCompleteContextReceipt(receipt, context);
            state = conversations.saveExpected(synchronizing.markResumeDeciding(clock.instant()), synchronizing.version());
            ReceptionConversation deciding = state;
            Map<String, Object> directive = resumeDirective(deciding);
            HermesResumeGateway.ResumeDecision decision = resumeGateway.decide(session.sessionId(),
                    new HermesResumeGateway.ResumeCommand(RESUME_CONTRACT_VERSION, resumeId, conversation.id(),
                            "decide:" + idempotencyKey, receipt, directive));
            if (decision == null || decision.action() == null) {
                ReceptionConversation human = failResumeAfterError(contactId, state, "INVALID_RESUME_DECISION");
                return new ResumeReceipt(human.resumeId(), human.resumeStatus(), "HUMAN", null,
                        false, "A conversa permanece com a arquiteta.");
            }
            if (decision.action() == HermesResumeGateway.Action.RETURN_TO_HUMAN) {
                ReceptionConversation human = conversations.saveExpected(deciding.returnResumeToHuman(
                        "retomada devolvida à arquiteta", clock.instant()), deciding.version());
                return new ResumeReceipt(human.resumeId(), human.resumeStatus(), "HUMAN", null,
                        false, "A conversa permanece com a arquiteta.");
            }
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE
                    && !provenResumeStep(deciding, decision)) {
                ReceptionConversation human = conversations.saveExpected(deciding.failResume(
                        "UNPROVEN_RESUME_STEP", clock.instant()), deciding.version());
                return new ResumeReceipt(human.resumeId(), human.resumeStatus(), "HUMAN", null,
                        false, "A conversa permanece com a arquiteta.");
            }
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE
                    && !safeResumeMessage(decision.message())) {
                ReceptionConversation human = conversations.saveExpected(deciding.failResume(
                        "UNSAFE_RESUME_MESSAGE", clock.instant()), deciding.version());
                return new ResumeReceipt(human.resumeId(), human.resumeStatus(), "HUMAN", null,
                        false, "A conversa permanece com a arquiteta.");
            }
            ReceptionConversation completed = conversations.saveExpected(deciding.completeResume(
                    decision.action().name(), decision.message(), clock.instant()), deciding.version());
            state = completed;
            if (decision.action() == HermesResumeGateway.Action.SEND_MESSAGE) {
                appendOutbound(completed, "resume:" + resumeId, resumeId, decision.message());
            }
            String customerMessage = decision.action() == HermesResumeGateway.Action.SEND_MESSAGE
                    ? decision.message() : null;
            return new ResumeReceipt(completed.resumeId(), completed.resumeStatus(), "URBA",
                    decision.message(), false, customerMessage);
        } catch (RuntimeException failure) {
            LOGGER.warn("resume transition failed closed for contact {}", contactId, failure);
            ReceptionConversation human = failResumeAfterError(contactId, state, SAFE_RESUME_FAILURE);
            return new ResumeReceipt(human.resumeId(), human.resumeStatus(), "HUMAN", null,
                    false, "A conversa permanece com a arquiteta.");
        }
    }

    private ReceptionConversation failResumeAfterError(String contactId, ReceptionConversation fallback,
                                                       String failureCode) {
        ReceptionConversation current = conversations.findByContactId(contactId).orElse(fallback);
        return conversations.save(current.failResume(failureCode, clock.instant()));
    }

    private static List<HermesResumeGateway.ContextMessage> resumeMessages(List<ReceptionMessage> messages) {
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
            return new HermesResumeGateway.ContextMessage(index + 1, message.eventId(), sender, role, content);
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

    /**
     * Hermes v1 canonicalizes the ordered message projection itself. Facts are
     * sent as context, but are intentionally outside this checksum contract.
     */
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
            // Hermes canonical JSON keeps supplementary Unicode characters as
            // UTF-8 rather than Jackson's escaped UTF-16 surrogate pairs.
            byte[] canonical = RESUME_JSON.writeValueAsString(projection).getBytes(StandardCharsets.UTF_8);
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception failure) {
            throw new IllegalStateException("resume checksum unavailable", failure);
        }
    }

    private Map<String, Object> resumeDirective(ReceptionConversation conversation) {
        Map<String, Object> operational = new LinkedHashMap<>();
        operational.put("commercialStage", conversation.commercialStage().name());
        operational.put("paymentStatus", conversation.paymentStatus().name());
        operational.put("selectedService", conversation.selectedService());
        operational.put("nextOperationalAction", conversation.paymentStatus() == PaymentStatus.CONFIRMED
                ? "BRIEFING" : "NONE");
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
        return List.of("system", "sistema", "tool", "ferramenta", "api", "database", "banco de dados",
                "http", "https", "exception", "exceção", "retry", "retentativa", "idempotency",
                "idempotência", "stack trace", "hermes", "icp", "internal", "interno",
                "problema no sistema", "url").stream().noneMatch(normalized::contains)
                && !normalized.matches(".*\\b(?:conversation|contact|turn|session|resume)[-_]?[a-z0-9-]+\\b.*")
                && !normalized.matches(".*\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b.*");
    }

    private static boolean provenResumeStep(ReceptionConversation conversation,
                                            HermesResumeGateway.ResumeDecision decision) {
        return conversation.paymentStatus() == PaymentStatus.CONFIRMED
                && conversation.selectedService() != null
                && decision.nextStep() != null
                && "BRIEFING".equalsIgnoreCase(decision.nextStep());
    }

    private void notifyHumanHandoff(ReceptionConversation conversation, String turnId) {
        if (handoffNotifications == null || conversation == null || !conversation.isHuman()) {
            return;
        }
        Instant now = clock.instant();
        List<CustomerFact> currentFacts = facts.findCurrentByContactId(conversation.contactId(), now);
        if (currentFacts == null) {
            currentFacts = List.of();
        }
        List<String> missing = policy.missingIcpFields(currentFacts, now);
        List<String> present = policy.mandatoryIcpFields().stream()
                .filter(field -> !missing.contains(field)).toList();
        HumanHandoffNotification notification = HumanHandoffNotification.create(
                HumanHandoffIds.idempotencyKey(conversation.id(), conversation.version()),
                conversation.id(), turnId, conversation.handoffReason(), conversation.selectedService(),
                conversation.commercialStage().name(), conversation.paymentStatus().name(),
                present, missing, now);
        try {
            handoffNotifications.notifyIfAbsent(notification);
        } catch (RuntimeException ignored) {
            // Human ownership and the visible acknowledgement remain safe
            // even when the optional internal notification sink is down.
        }
    }

    private void appendHumanDecision(ReceptionConversation conversation, String eventId,
                                     String correlationId, String text) {
        ReceptionMessage message = new ReceptionMessage(UUID.randomUUID().toString(),
                ReceptionEventIds.outbound(eventId, conversation.id()), correlationId, conversation.id(),
                conversation.contactId(), ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT, text, null, null, clock.instant());
        transcript.appendIfAbsent(message);
    }

    public Map<String, Object> projection(String contactId) {
        ReceptionConversation conversation = conversations.findByContactId(contactId).orElse(null);
        List<CustomerFact> customerFacts = conversation == null ? List.of() : facts.findByContactId(contactId);
        List<ReceptionMessage> messages = conversation == null ? List.of()
                : transcript.findByConversationId(conversation.id());
        List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> toolLedger = invocations == null
                ? List.of() : invocations.findByContactId(contactId);
        List<Map<String, Object>> safeToolLedger = toolLedger.stream().map(invocation -> {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("toolName", invocation.toolName().wireName());
            evidence.put("status", invocation.status().name());
            evidence.put("resultCode", invocation.resultCode());
            return evidence;
        }).toList();
        NonProspectPolicy.State probeState = nonProspectStates.getOrDefault(
                contactId, NonProspectPolicy.State.initial());
        boolean commercialOpportunityCreated = conversation != null
                && (conversation.selectedService() != null
                || conversation.termsStatus() != br.com.urbana.connect.domain.reception.model.TermsStatus.NOT_PRESENTED
                || conversation.paymentStatus() != PaymentStatus.NOT_STARTED);
        Map<String, Object> projection = new LinkedHashMap<>();
        projection.put("contactId", contactId);
        projection.put("conversation", conversation == null ? Map.of() : conversation);
        projection.put("ownership", conversation == null || conversation.mode() == ReceptionMode.AI
                ? "URBA" : "HUMAN");
        projection.put("resumeStatus", conversation == null ? ResumeStatus.NONE.name()
                : conversation.resumeStatus().name());
        projection.put("resumeId", conversation == null ? null : conversation.resumeId());
        projection.put("controlAvailability", conversation != null && conversation.mode() == ReceptionMode.HUMAN
                ? Map.of("recordHumanMessage", true, "returnToUrba", true,
                "approvePaymentProof", conversation.paymentStatus() == PaymentStatus.PROOF_RECEIVED)
                : Map.of("recordHumanMessage", false, "returnToUrba", false,
                "approvePaymentProof", conversation != null
                        && conversation.paymentStatus() == PaymentStatus.PROOF_RECEIVED));
        projection.put("facts", customerFacts);
        if (conversation != null && privateLinks != null && contactId.startsWith("poc:")) {
            messages = java.util.stream.Stream.concat(messages.stream(),
                            privateLinks.simulatorMessages(contactId).stream())
                    .sorted(Comparator.comparing(ReceptionMessage::createdAt))
                    .toList();
        }
        projection.put("messages", messages);
        projection.put("turn", turns.findLatestByContactId(contactId)
                .map(ReceptionOrchestrator::safeTurnProjection).orElse(null));
        projection.put("toolInvocations", safeToolLedger);
        projection.put("hermesChatCalls", hermesChatCallsByContact.getOrDefault(contactId, new LongAdder()).sum());
        projection.put("lightProbesUsed", probeState.lightProbesUsed());
        projection.put("commercialOpportunityCreated", commercialOpportunityCreated);
        return projection;
    }

    private static Map<String, Object> safeTurnProjection(ReceptionTurn turn) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("status", turn.status().name());
        summary.put("correlationId", turn.correlationId());
        summary.put("attempt", turn.attempt());
        summary.put("retryAllowed", turn.retryAllowed());
        summary.put("failureClass", turn.failureClass());
        summary.put("acceptedAt", turn.acceptedAt());
        summary.put("startedAt", turn.startedAt());
        summary.put("finishedAt", turn.finishedAt());
        return summary;
    }

    private TurnReceipt processNew(List<InboundConversationEvent> events) {
        InboundConversationEvent first = events.getFirst();
        InboundConversationEvent last = events.getLast();
        Instant now = first.occurredAt();
        ReceptionConversation conversation = conversations.findByContactId(first.contactId())
                .orElseGet(() -> conversations.save(ReceptionConversation.start(first.contactId(), now)));
        String correlationId = UUID.randomUUID().toString();
        List<ReceptionMessage> inboundMessages = new ArrayList<>();
        for (InboundConversationEvent event : events) {
            ReceptionMessage inbound = new ReceptionMessage(UUID.randomUUID().toString(), event.eventId(),
                    correlationId, conversation.id(), event.contactId(), ReceptionMessageDirection.INBOUND,
                    ReceptionMessageSender.CONTACT, event.type(),
                    event.conversationalText().isBlank() ? null : event.conversationalText(),
                    event.mediaFixture(), event.providerMessageId(), event.occurredAt());
            if (transcript.appendIfAbsent(inbound)) {
                inboundMessages.add(inbound);
            }
        }
        if (inboundMessages.isEmpty()) {
            ReceptionMessage duplicate = transcript.findByEventId(last.eventId())
                    .orElseThrow(() -> new IllegalStateException("inbound event disappeared during append"));
            return duplicateReceipt(last, duplicate);
        }
        return processPersisted(events, conversation, inboundMessages, correlationId, now);
    }

    private TurnReceipt recoverPersistedInbound(InboundConversationEvent event, ReceptionMessage inbound) {
        ReceptionConversation conversation = conversations.findByContactId(event.contactId())
                .orElseGet(() -> conversations.save(ReceptionConversation.start(event.contactId(), event.occurredAt())));
        return processPersisted(List.of(event), conversation, List.of(inbound), inbound.correlationId(),
                inbound.createdAt());
    }

    private TurnReceipt processPersisted(List<InboundConversationEvent> events,
                                         ReceptionConversation conversation,
                                         List<ReceptionMessage> inboundMessages,
                                         String correlationId,
                                         Instant now) {
        InboundConversationEvent first = events.getFirst();
        InboundConversationEvent last = events.getLast();
        Optional<ReceptionTurn> activePrior = turns.findLatestByContactId(first.contactId())
                .filter(ReceptionTurn::isActiveOrUncertain)
                .filter(prior -> inboundMessages.stream().noneMatch(message ->
                        prior.inboundMessageIds().contains(message.id())));
        if (activePrior.isPresent()) {
            return inProgressReceipt(last, activePrior.orElseThrow());
        }
        // A withdrawal is a safety action, not a conversational answer. Record
        // it before the human and paid-inference gates so a paused conversation
        // or exhausted balance can never preserve stale notice permission.
        boolean withdrawalRecorded = recordNoticeWithdrawalBeforeGates(events, now);
        // An explicit queue query is a deterministic receipt. Hermes stays paused.
        if (conversation.mode() == ReceptionMode.HUMAN) {
            if (events.size() == 1 && isHandoffStatusQuery(conversation, last)) {
                AgentOutput status = new AgentOutput(
                        "Seu atendimento continua com a equipe neste WhatsApp. Ainda não há previsão de resposta. "
                                + "Não precisa repetir seu pedido.", AgentNextAction.NONE);
                ReceptionTurn query = new ReceptionTurn(UUID.randomUUID().toString(), correlationId,
                        first.contactId(), "human:" + conversation.id(), List.of(inboundMessages.getFirst().id()),
                        ReceptionTurnStatus.QUEUED, null, null, AgentUsage.empty(), null)
                        .start(now).complete(AgentUsage.empty(), clock.instant(), status);
                turns.save(query);
                appendOutbound(conversation, last.eventId() + OUTBOUND_EVENT_SUFFIX, correlationId, status.message());
                metrics.recordTurn(query);
                return new TurnReceipt(last.eventId(), correlationId, TurnStatus.COMPLETED, status, null);
            }
            String acknowledgement = events.stream().anyMatch(InboundConversationEvent::isPaymentProof)
                    ? SAFE_PAYMENT_PROOF_HANDOFF_MESSAGE : StatefulDomainToolService.HUMAN_HANDOFF_ACK;
            if (!withdrawalRecorded && !AiFundsHandoff.isQueued(conversation)) {
                ensureHandoffAck(conversation, correlationId, now, acknowledgement);
            }
            ReceptionTurn blockedTurn = new ReceptionTurn(UUID.randomUUID().toString(), correlationId,
                    first.contactId(), "human:" + conversation.id(), inboundMessages.stream()
                            .map(ReceptionMessage::id).toList(),
                    ReceptionTurnStatus.QUEUED, null, null, AgentUsage.empty(), null)
                    .blockByHuman(now);
            turns.save(blockedTurn);
            metrics.recordTurn(blockedTurn);
            return new TurnReceipt(last.eventId(), correlationId, TurnStatus.BLOCKED_BY_HUMAN, null, null);
        }

        if (!paidInferenceAllowed()) {
            return blockForAiFunds(conversation, events, inboundMessages, correlationId, now);
        }

        return startTurn(events, conversation, inboundMessages, correlationId, now);
    }

    private boolean isHandoffStatusQuery(ReceptionConversation conversation, InboundConversationEvent event) {
        if (event.type() != ReceptionMessageType.TEXT || AiFundsHandoff.isQueued(conversation)
                || !event.conversationalText().strip().matches("(?iu)(qual o )?status do atendimento[?]?")) {
            return false;
        }
        String ack = StatefulDomainToolService.handoffAckEventId(conversation);
        return handoffConfirmations.findById(ack)
                .or(() -> handoffConfirmations.latestForConversation(conversation.id()))
                .map(HandoffConfirmation::delivered)
                .orElseGet(() -> transcript.findByEventId(ack).isPresent());
    }

    /**
     * Records only an unambiguous notice withdrawal before ownership or funds
     * can suppress the normal turn. It never publishes a message, changes the
     * conversation mode, or touches another contracting unit.
     */
    private boolean recordNoticeWithdrawalBeforeGates(List<InboundConversationEvent> events, Instant now) {
        if (noticePreferences == null) {
            return false;
        }
        Optional<InboundConversationEvent> withdrawal = events.stream()
                .filter(event -> NoticePreferenceService.decisionFor(
                                event.interactiveReplyId(), event.conversationalText())
                        .filter(status -> status
                                == br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.WITHDRAWN)
                        .isPresent())
                .findFirst();
        if (withdrawal.isEmpty()) {
            return false;
        }
        InboundConversationEvent choice = withdrawal.orElseThrow();
        String messageId = transcript.findByEventId(choice.eventId())
                .map(ReceptionMessage::id).orElse(choice.eventId());
        try {
            return noticePreferences.withdrawIfExplicit(choice.contactId(),
                    choice.interactiveReplyId(), choice.conversationalText(), messageId,
                    choice.eventId(), now);
        } catch (RuntimeException ignored) {
            // A malformed choice stays a normal inbound and never becomes an
            // implicit permission or a customer-visible failure.
            return false;
        }
    }

    private TurnReceipt blockForAiFunds(ReceptionConversation conversation,
                                        List<InboundConversationEvent> events,
                                        List<ReceptionMessage> inboundMessages,
                                        String correlationId, Instant now) {
        InboundConversationEvent first = events.getFirst();
        InboundConversationEvent last = events.getLast();
        boolean newlyQueued = conversation.mode() != ReceptionMode.HUMAN;
        ReceptionConversation human = newlyQueued
                ? conversations.save(conversation.requestHumanHandoff(AiFundsHandoff.REASON, now))
                : conversation;
        ReceptionTurn blocked = new ReceptionTurn(UUID.randomUUID().toString(), correlationId,
                first.contactId(), "ai-funds:" + human.id(), inboundMessages.stream()
                        .map(ReceptionMessage::id).toList(),
                ReceptionTurnStatus.QUEUED, null, null, AgentUsage.empty(), null)
                .blockByHuman(now);
        turns.save(blocked);
        if (newlyQueued) {
            notifyHumanHandoff(human, blocked.id());
        }
        metrics.recordTurn(blocked);
        return new TurnReceipt(last.eventId(), correlationId, TurnStatus.BLOCKED_BY_HUMAN, null, null);
    }

    private TurnReceipt blockRunningTurnForAiFunds(ReceptionTurn turn, String eventId) {
        Instant now = clock.instant();
        ReceptionConversation current = conversations.findByContactId(turn.contactId())
                .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
        boolean newlyQueued = current.mode() != ReceptionMode.HUMAN;
        ReceptionConversation human = newlyQueued
                ? conversations.save(current.requestHumanHandoff(AiFundsHandoff.REASON, now))
                : current;
        ReceptionTurn blocked = turn.blockByHuman(now);
        turns.save(blocked);
        if (newlyQueued) {
            notifyHumanHandoff(human, blocked.id());
        }
        metrics.recordTurn(blocked, toolLedger(turn));
        return new TurnReceipt(eventId, turn.correlationId(), TurnStatus.BLOCKED_BY_HUMAN, null, null);
    }

    private TurnReceipt blockRetryForHumanOwnership(InboundConversationEvent event,
                                             ReceptionConversation conversation,
                                             ReceptionTurn failedTurn) {
        Instant now = event.occurredAt();
        boolean newlyQueued = conversation.mode() != ReceptionMode.HUMAN;
        ReceptionConversation human = newlyQueued
                ? conversations.save(conversation.requestHumanHandoff(AiFundsHandoff.REASON, now))
                : conversation;
        ReceptionTurn blocked = ReceptionTurn.queued(UUID.randomUUID().toString(),
                        failedTurn.correlationId(), event.contactId(), failedTurn.hermesSessionId(),
                        failedTurn.inboundMessageIds(), now, failedTurn.historyCheckpoint())
                .blockByHuman(now);
        turns.save(blocked);
        if (newlyQueued) {
            notifyHumanHandoff(human, blocked.id());
        }
        metrics.recordTurn(blocked);
        return new TurnReceipt(event.eventId(), blocked.correlationId(), TurnStatus.BLOCKED_BY_HUMAN,
                null, null);
    }

    private static List<InboundConversationEvent> deduplicateEvents(List<InboundConversationEvent> events) {
        Map<String, InboundConversationEvent> byEventId = new LinkedHashMap<>();
        events.forEach(event -> byEventId.putIfAbsent(event.eventId(), event));
        return List.copyOf(byEventId.values());
    }

    private TurnReceipt retry(InboundConversationEvent event, ReceptionMessage inbound,
                              ReceptionTurn failedTurn) {
        ReceptionConversation conversation = conversations.findByContactId(event.contactId())
                .orElseThrow(() -> new IllegalStateException("conversation does not exist for retry"));
        if (conversation.isHuman() || !paidInferenceAllowed()) {
            return blockRetryForHumanOwnership(event, conversation, failedTurn);
        }
        ReceptionTurn retryTurn;
        String sessionId = failedTurn.hermesSessionId();
        try {
            sessionId = hermes.resolve(event.contactId()).sessionId();
            retryTurn = ReceptionTurn.queued(failedTurn.id(), failedTurn.correlationId(), failedTurn.contactId(),
                    sessionId, failedTurn.inboundMessageIds(), event.occurredAt(),
                    captureHistoryCheckpoint(sessionId)).start(event.occurredAt());
        } catch (RuntimeException exception) {
            retryTurn = failedTurn.start(event.occurredAt());
            turns.save(retryTurn);
            return failedTurn(List.of(event), conversation, retryTurn, exception);
        }
        turns.save(retryTurn);
        ReceptionTurn activeRetryTurn = retryTurn;
        try {
            if (leases == null) {
                return runTurn(List.of(event), conversation, activeRetryTurn);
            }
            return leases.withLease(sessionId, activeRetryTurn.id(), event.contactId(), event.eventId(),
                    () -> runTurn(List.of(event), conversation, activeRetryTurn));
        } catch (RuntimeException exception) {
            recordLeaseBlockIfApplicable(exception, activeRetryTurn);
            return handleTurnFailure(List.of(event), conversation, activeRetryTurn, exception);
        }
    }

    private HermesSessionService.SessionResolution resolveBeforeDispatch(String contactId) {
        try {
            return hermes.resolve(contactId);
        } catch (HermesSessionsException failure) {
            // No chat has been sent. Retry once a rejected connection or a
            // session title/id conflict (Hermes uses 400 invalid_title and 409).
            if (!failure.retryAllowed()
                    || (failure.status() != 0 && failure.status() != 400 && failure.status() != 409)
                    || conversations.findByContactId(contactId).orElseThrow().isHuman()
                    || !paidInferenceAllowed()) {
                throw failure;
            }
            // Resolve again so a concurrent creator's winning link takes precedence.
            return hermes.resolve(contactId);
        }
    }

    private TurnReceipt blockForExistingHuman(ReceptionTurn turn, String eventId) {
        ReceptionTurn blocked = turn.blockByHuman(clock.instant());
        turns.save(blocked);
        metrics.recordTurn(blocked);
        return new TurnReceipt(eventId, turn.correlationId(), TurnStatus.BLOCKED_BY_HUMAN, null, null);
    }

    private TurnReceipt sessionUnavailable(InboundConversationEvent last, ReceptionTurn turn,
                                           RuntimeException failure) {
        ReceptionConversation current = conversations.findByContactId(last.contactId()).orElseThrow();
        if (current.isHuman()) {
            return blockForExistingHuman(turn, last.eventId());
        }
        if (!paidInferenceAllowed()) {
            return blockRunningTurnForAiFunds(turn, last.eventId());
        }
        // A failed session resolution/recovery can leave an empty session,
        // never a chat to reconcile. No automated message was dispatched.
        LOGGER.warn("reception_session_unavailable correlationId={} phase={} status={}",
                turn.correlationId(),
                failure instanceof HermesSessionsException hermesFailure
                        ? hermesFailure.phase() : failure.getClass().getSimpleName(),
                failure instanceof HermesSessionsException hermesFailure ? hermesFailure.status() : 0);
        AgentOutput output = new AgentOutput(
                "Não consegui iniciar o atendimento. Por favor, reenvie sua mensagem por aqui em alguns instantes.",
                AgentNextAction.AWAIT_CUSTOMER);
        appendOutbound(current, last.eventId() + OUTBOUND_EVENT_SUFFIX, turn.correlationId(), output.message());
        ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), output);
        turns.save(completed);
        metrics.recordTurn(completed);
        return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.COMPLETED, output, null);
    }

    private TurnReceipt startTurn(List<InboundConversationEvent> events,
                                  ReceptionConversation conversation,
                                  List<ReceptionMessage> inboundMessages,
                                  String correlationId,
                                  Instant startedAt) {
        InboundConversationEvent first = events.getFirst();
        InboundConversationEvent last = events.getLast();
        ReceptionTurn turn;
        HermesSessionService.SessionResolution resolution;
        try {
            resolution = resolveBeforeDispatch(first.contactId());
            turn = ReceptionTurn.queued(UUID.randomUUID().toString(), correlationId, first.contactId(),
                    resolution.sessionId(), inboundMessages.stream().map(ReceptionMessage::id).toList(),
                    startedAt, captureHistoryCheckpoint(resolution.sessionId())).start(startedAt);
        } catch (RuntimeException exception) {
            turn = ReceptionTurn.queued(UUID.randomUUID().toString(), correlationId, first.contactId(),
                    "pending:" + first.contactId(), inboundMessages.stream().map(ReceptionMessage::id).toList(),
                    startedAt, null).start(startedAt);
            turns.save(turn);
            if (exception instanceof HermesSessionsException failure) {
                return sessionUnavailable(last, turn, failure);
            }
            return failedTurn(events, conversation, turn, exception);
        }
        turns.save(turn);
        ReceptionTurn activeTurn = turn;
        try {
            if (leases == null) {
                return runTurn(events, conversation, activeTurn);
            }
            return leases.withLease(resolution.sessionId(), activeTurn.id(), first.contactId(), last.eventId(),
                    events.stream().map(InboundConversationEvent::eventId).toList(),
                    () -> runTurn(events, conversation, activeTurn));
        } catch (RuntimeException exception) {
            recordLeaseBlockIfApplicable(exception, activeTurn);
            return handleTurnFailure(events, conversation, activeTurn, exception);
        }
    }

    private TurnReceipt processNonProspect(List<InboundConversationEvent> events,
                                           ReceptionConversation conversation,
                                           List<ReceptionMessage> inboundMessages,
                                           String correlationId,
                                           String policyInput) {
        InboundConversationEvent last = events.getLast();
        NonProspectPolicy.State state = nonProspectStates.getOrDefault(
                last.contactId(), NonProspectPolicy.State.initial());
        NonProspectPolicy.Decision decision = nonProspectPolicy.decide(policyInput, state);
        nonProspectStates.put(last.contactId(), decision.nextState());
        ReceptionConversation canonical = conversation;
        if (decision.disposition() == NonProspectPolicy.Disposition.OFFER_HUMAN) {
            canonical = conversations.save(conversation.requestHumanHandoff(
                    decision.output().handoffReason() == null
                            ? "pedido não comercial não confirmado" : decision.output().handoffReason(),
                    last.occurredAt()));
        }
        ReceptionTurn turn = new ReceptionTurn(UUID.randomUUID().toString(), correlationId, last.contactId(),
                "policy:" + canonical.id(), inboundMessages.stream().map(ReceptionMessage::id).toList(),
                ReceptionTurnStatus.QUEUED, null, null, AgentUsage.empty(), null).start(last.occurredAt());
        turns.save(turn);
        if (canonical.isHuman()) {
            notifyHumanHandoff(canonical, turn.id());
        }
        appendOutbound(canonical, last.eventId() + OUTBOUND_EVENT_SUFFIX, correlationId, decision.output().message());
        ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), decision.output());
        turns.save(completed);
        metrics.recordTurn(completed);
        return new TurnReceipt(last.eventId(), correlationId, TurnStatus.COMPLETED, decision.output(), null);
    }

    private List<SchedulingHandoffService.SchedulingHandoffView> currentPurchaseHandoffs(
            String contactId, ReceptionConversation conversation) {
        if (schedulingHandoffs == null) {
            return List.of();
        }
        List<SchedulingHandoffService.SchedulingHandoffView> views =
                schedulingHandoffs.handoffsFor(contactId, conversation.id());
        if (views == null || views.isEmpty()) {
            return views == null ? List.of() : views;
        }
        if (contractingOrders != null) {
            Optional<br.com.urbana.connect.domain.reception.model.ContractingOrder> currentOrder =
                    contractingOrders.findByConversationId(conversation.id());
            if (currentOrder != null && currentOrder.isPresent()) {
                var currentUnits = currentOrder.orElseThrow().items().stream()
                        .map(item -> item.contractingUnitId())
                        .collect(java.util.stream.Collectors.toSet());
                return views.stream()
                        .filter(Objects::nonNull)
                        .filter(view -> currentUnits.contains(view.contractingUnitId()))
                        .toList();
            }
        }
        String currentUnitId = conversation.contractingUnitId();
        if (currentUnitId != null && !currentUnitId.isBlank()) {
            return views.stream()
                    .filter(Objects::nonNull)
                    .filter(view -> currentUnitId.equals(view.contractingUnitId()))
                    .toList();
        }
        return views;
    }

    private TurnReceipt runTurn(List<InboundConversationEvent> events, ReceptionConversation initial,
                                ReceptionTurn turn) {
        InboundConversationEvent first = events.getFirst();
        InboundConversationEvent last = events.getLast();
        if (conversations.findByContactId(first.contactId()).orElse(initial).isHuman()) {
            return blockForExistingHuman(turn, last.eventId());
        }
        if (noticePreferences != null && !initial.isHuman()) {
            boolean onlyNoticeChoices = events.stream().allMatch(event -> NoticePreferenceService.isNoticeReply(
                    event.interactiveReplyId(), event.conversationalText()));
            Optional<InboundConversationEvent> noticeChoice = events.stream()
                    .filter(event -> NoticePreferenceService.isNoticeReply(
                            event.interactiveReplyId(), event.conversationalText()))
                    .reduce((firstChoice, nextChoice) -> nextChoice);
            if (noticeChoice.isPresent()) {
                InboundConversationEvent choice = noticeChoice.orElseThrow();
                boolean recorded = false;
                String choiceMessageId = transcript.findByEventId(choice.eventId())
                        .map(ReceptionMessage::id).orElse(choice.eventId());
                try {
                    recorded = noticePreferences.handleReply(first.contactId(),
                            choice.interactiveReplyId(), choice.conversationalText(),
                            choiceMessageId, choice.eventId(), choice.occurredAt());
                } catch (RuntimeException ignored) {
                    // A malformed choice must not become a customer-visible
                    // failure or an implicit permission.
                }
                if (!paidInferenceAllowed()) {
                    return blockRunningTurnForAiFunds(turn, last.eventId());
                }
                if (recorded && onlyNoticeChoices) {
                    var decision = NoticePreferenceService.decisionFor(
                            choice.interactiveReplyId(), choice.conversationalText()).orElse(null);
                    String ack = decision == br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.GRANTED
                            ? "Você receberá os avisos opcionais desta contratação pelo WhatsApp."
                            : "Você dispensou os avisos opcionais. O link de agendamento faz parte da contratação "
                            + "e será encaminhado após a aprovação da ficha.";
                    ReceptionConversation canonical = conversations.findByContactId(first.contactId())
                            .orElse(initial);
                    appendOutbound(canonical, last.eventId() + ":notice-choice",
                            turn.correlationId(), ack);
                    AgentOutput output = new AgentOutput(ack, AgentNextAction.AWAIT_CUSTOMER);
                    ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), output);
                    turns.save(completed);
                    metrics.recordTurn(completed);
                    return new TurnReceipt(last.eventId(), turn.correlationId(),
                            TurnStatus.COMPLETED, output, null);
                }
            }
        }
        if (!paidInferenceAllowed()) {
            return blockRunningTurnForAiFunds(turn, last.eventId());
        }
        String inboundText = events.stream()
                .map(InboundConversationEvent::conversationalText)
                .filter(text -> text != null && !text.isBlank())
                .reduce((left, right) -> left + "\n" + right).orElse("");
        if (briefingLinks != null && BriefingLinkRequestDetector.matches(inboundText)) {
            BriefingLinkDeliveryService.ReissueResult reissued = null;
            try {
                reissued = briefingLinks.reissueRequestedLink(
                        first.contactId(), inboundText, last.occurredAt());
            } catch (RuntimeException unavailable) {
                LOGGER.warn("briefing_link_reissue_failed contact={} reason={}",
                        first.contactId(), unavailable.getClass().getSimpleName());
            }
            if (reissued != null
                    && reissued.outcome()
                    == BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED
                    && reissued.linkOptional().isPresent()) {
                String link = reissued.linkOptional().orElseThrow();
                if (privateLinks != null) {
                    privateLinks.showBriefingInSimulator(initial, reissued.unitId(),
                            reissued.environmentLabel(), link);
                }
                // The durable transcript and turn keep only a redacted marker;
                // the locator exists only in the channel-bound receipt.
                appendOutbound(initial, last.eventId() + ":briefing-link",
                        turn.correlationId(), BRIEFING_LINK_REISSUED_REDACTED);
                AgentOutput stored = new AgentOutput(BRIEFING_LINK_REISSUED_REDACTED,
                        AgentNextAction.AWAIT_CUSTOMER);
                ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), stored);
                turns.save(completed);
                metrics.recordTurn(completed);
                String label = reissued.environmentLabel();
                String labelSuffix = label == null || label.isBlank() ? "" : " — " + label;
                AgentOutput channel = new AgentOutput(
                        "Aqui está o link da sua ficha do ambiente (briefing)"
                                + labelSuffix + ": " + link
                                + "\nO acesso continua exigindo a confirmação pelo WhatsApp desta contratação.",
                        AgentNextAction.AWAIT_CUSTOMER);
                return new TurnReceipt(last.eventId(), turn.correlationId(),
                        TurnStatus.COMPLETED, channel, null);
            }
            if (reissued != null) {
                String message = briefingReissueMessage(reissued);
                appendOutbound(initial, last.eventId() + ":briefing-status",
                        turn.correlationId(), message);
                AgentOutput output = new AgentOutput(message, AgentNextAction.AWAIT_CUSTOMER);
                ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), output);
                turns.save(completed);
                metrics.recordTurn(completed);
                return new TurnReceipt(last.eventId(), turn.correlationId(),
                        TurnStatus.COMPLETED, output, null);
            }
        }
        if (schedulingHandoffs != null && SchedulingQueryDetector.matches(inboundText)) {
            var handoffViews = currentPurchaseHandoffs(first.contactId(), initial);
            var reply = SchedulingQueryResponder.respond(handoffViews, inboundText);
            if (privateLinks != null) {
                for (var confirmed : SchedulingQueryResponder.confirmedLinks(handoffViews, inboundText)) {
                    privateLinks.showSchedulingInSimulator(initial, confirmed.unitLabel(),
                            confirmed.bookingUrl());
                }
            }
            appendOutbound(initial, last.eventId() + ":scheduling-query",
                    turn.correlationId(), reply.storedMessage());
            AgentOutput stored = new AgentOutput(reply.storedMessage(),
                    AgentNextAction.AWAIT_CUSTOMER);
            ReceptionTurn completed = turn.complete(AgentUsage.empty(), clock.instant(), stored);
            turns.save(completed);
            metrics.recordTurn(completed);
            AgentOutput channel = new AgentOutput(reply.channelMessage(),
                    AgentNextAction.AWAIT_CUSTOMER);
            return new TurnReceipt(last.eventId(), turn.correlationId(),
                    TurnStatus.COMPLETED, channel, null);
        }
        ReceptionConversation beforeChat = initial;
        Optional<InboundConversationEvent> interactiveSelection = events.stream()
                .filter(event -> event.type() == ReceptionMessageType.INTERACTIVE
                        && event.interactiveReplyId() != null)
                .findFirst();
        if (interactiveSelection.isPresent()) {
            InboundConversationEvent selection = interactiveSelection.orElseThrow();
            String service = policy.serviceTypeForInteractiveReply(selection.interactiveReplyId());
            beforeChat = conversations.save(policy.selectService(
                    beforeChat, service, last.occurredAt()));
            persistInteractiveServiceFact(first.contactId(), service, selection);
        }
        Optional<InboundConversationEvent> acceptance = events.stream()
                .filter(event -> policy.isExplicitTermsAcceptance(event.conversationalText())).findFirst();
        if (beforeChat.termsStatus() == TermsStatus.PRESENTED && acceptance.isPresent()
                && termsAcceptance != null && beforeChat.activeTermsConsentId() != null) {
            InboundConversationEvent accepted = acceptance.get();
            ReceptionMessage acceptanceMessage = transcript.findByEventId(accepted.eventId()).orElseThrow();
            ReceptionConversation acceptedConversation = termsAcceptance.recordAcceptance(beforeChat,
                    accepted.eventId(), acceptanceMessage.id(), acceptanceMessage.text(),
                    accepted.occurredAt(), policy);
            beforeChat = termsAcceptance.persistsConversation()
                    ? acceptedConversation : conversations.save(acceptedConversation);
        }
        Optional<InboundConversationEvent> proof = events.stream()
                .filter(InboundConversationEvent::isPaymentProof).findFirst();
        if (proof.isPresent() && initial.paymentStatus() == PaymentStatus.PREPARED) {
            ReceptionConversation proofBase = beforeChat.paymentStatus() == PaymentStatus.PREPARED
                    ? beforeChat : conversations.findByContactId(first.contactId()).orElse(beforeChat);
            beforeChat = conversations.save(policy.receivePaymentProof(proofBase, proof.get().occurredAt()));
            ReceptionConversation human = beforeChat.requestHumanHandoff(
                    "comprovante de pagamento aguardando validação da arquiteta", proof.get().occurredAt());
            if (human != beforeChat) {
                human = conversations.save(human);
            }
            notifyHumanHandoff(human, turn.id());
            ensureHandoffAck(human, turn.correlationId(), clock.instant(), SAFE_PAYMENT_PROOF_HANDOFF_MESSAGE);
            ensureHandoffConfirmation(human, StatefulDomainToolService.PAYMENT_PROOF_HANDOFF_ACK);
            ReceptionTurn blocked = turn.blockByHuman(clock.instant());
            turns.save(blocked);
            metrics.recordTurn(blocked, invocations == null ? List.of() : invocations.findByTurnId(turn.id()));
            return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.BLOCKED_BY_HUMAN, null, null);
        }
        String input = events.stream().map(InboundConversationEvent::conversationalText)
                .filter(text -> text != null && !text.isBlank())
                .reduce((left, right) -> left + "\n" + right).orElse("");
        List<String> images = events.stream()
                .filter(event -> event.mediaFixture() != null
                        && (event.type() == ReceptionMessageType.IMAGE
                        || event.type() == ReceptionMessageType.PAYMENT_PROOF
                        || event.isPaymentProof()))
                .map(InboundConversationEvent::mediaFixture).toList();
        hermesChatCallsByContact.computeIfAbsent(first.contactId(), ignored -> new LongAdder()).increment();
        HermesSessionsGateway.HermesChatResult chat = chatWithDelayTracking(first.contactId(),
                new HermesSessionsGateway.HermesChatRequest(input, images, null, null, null), turn);
        turn = rebindTurnIfSessionChanged(turn, chat.effectiveSessionId());
        ReceptionConversation canonical = conversations.findByContactId(first.contactId()).orElse(beforeChat);
        // An inbound message cannot accept terms that Hermes has only just
        // prepared in this same turn.  Only the pre-chat checkpoint above may
        // consume an acceptance, and only for terms already visible to the
        // person before this inbound event.
        List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> ledger = invocations == null
                ? List.of() : invocations.findByTurnId(turn.id());
        // The handoff tool may have changed the authoritative conversation
        // while Hermes was generating this turn. Human mode is terminal for
        // automated publication, so do not pass the agent output through the
        // commercial policy, which intentionally rejects human-mode checks.
        if (canonical.mode() == ReceptionMode.HUMAN) {
            if (!AiFundsHandoff.isQueued(canonical)) {
                ensureHandoffAck(canonical, turn.correlationId(), clock.instant());
                ensureHandoffConfirmation(canonical, StatefulDomainToolService.HUMAN_HANDOFF_ACK);
            }
            ReceptionTurn blocked = turn.blockByHuman(clock.instant());
            turns.save(blocked);
            metrics.recordTurn(blocked, ledger);
            return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.BLOCKED_BY_HUMAN, null, null);
        }
        // Hermes still owns the phrasing, but commercial checkpoints remain
        // authoritative. A premature briefing/payment claim is replaced with
        // a customer-safe checkpoint instead of becoming an application
        // failure or exposing an internal rejection.
        AgentOutput candidate = parser.parse(chat.content());
        if (schedulingHandoffs != null
                && SchedulingQueryDetector.claimsLinkSent(candidate.message())) {
            var handoffViews = currentPurchaseHandoffs(first.contactId(), canonical);
            boolean confirmed = !handoffViews.isEmpty()
                    && handoffViews.stream().allMatch(view ->
                    view.handoffReady() || view.sentAt() != null);
            if (!confirmed) {
                candidate = new AgentOutput(
                        SchedulingQueryResponder.respond(handoffViews, inboundText).storedMessage(),
                        AgentNextAction.AWAIT_CUSTOMER);
            }
        }
        AgentOutput output;
        try {
            output = policy.reconcileOutput(candidate, canonical);
        } catch (IllegalArgumentException rejection) {
            LOGGER.warn("reception_output_rejected correlationId={} reason={}",
                    turn.correlationId(), rejection.getClass().getSimpleName());
            output = safeOutputAfterRejection(canonical, ledger);
        }
        ReceptionTurn currentTurn = turns.findById(turn.id()).orElse(null);
        if (currentTurn != null && (currentTurn.isTerminal()
                || currentTurn.status() == ReceptionTurnStatus.RECONCILING)) {
            return new TurnReceipt(last.eventId(), currentTurn.correlationId(),
                    turnStatus(currentTurn.status()), currentTurn.output(), currentTurn.failureClass());
        }
        var terms = TermsPresentationResources.latest(ledger);
        String quoted = TermsPresentationResources.withQuote(
                terms.isPresent() ? terms.get().resultPayload() : null, output.message());
        String customerMessage = ensureInitialPresentation(canonical, quoted);
        if (noticePreferences != null) {
            if (noticeOfferForTurn(canonical, ledger, customerMessage)) {
                customerMessage = NoticePreferenceService.withOffer(customerMessage);
            } else if (termsDisclosedThisTurn(ledger, customerMessage)) {
                // A repeated terms turn after the order was already offered
                // must not ask the notice question again, even when the model
                // wrote only a bare question without the reply commands.
                customerMessage = NoticePreferenceService.withoutOffer(customerMessage);
            }
        }
        output = new AgentOutput(customerMessage, output.nextAction());
        if (hasNewerInboundThan(canonical, last)) {
            ReceptionTurn stale = turn.failSafeToRetry("STALE_INBOUND_BEFORE_PUBLICATION", clock.instant());
            turns.save(stale);
            metrics.recordTurn(stale, ledger);
            return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.FAILED_SAFE_TO_RETRY,
                    null, "STALE_INBOUND_BEFORE_PUBLICATION");
        }
        ReceptionMessage outbound = appendOutbound(canonical, last.eventId() + OUTBOUND_EVENT_SUFFIX, turn.correlationId(), customerMessage);
        canonical = recordTermsPresentationIfNeeded(canonical, ledger, turn, outbound);
        ReceptionTurn completed = turn.complete(chat.usage(), clock.instant(), output);
        turns.save(completed);
        metrics.recordTurn(completed, ledger);
        TurnStatus status = canonical.mode() == ReceptionMode.HUMAN
                ? TurnStatus.BLOCKED_BY_HUMAN : TurnStatus.COMPLETED;
        return new TurnReceipt(last.eventId(), turn.correlationId(), status, output, null);
    }

    private AgentOutput safeOutputAfterRejection(ReceptionConversation conversation,
                                                 List<DomainToolInvocation> ledger) {
        boolean fiscalFormSent = ledger != null && ledger.stream().anyMatch(invocation ->
                invocation.toolName() == DomainToolName.COLLECT_FISCAL_DATA
                        && invocation.status() == DomainToolInvocationStatus.SUCCEEDED);
        return switch (conversation.paymentStatus()) {
            case PROOF_RECEIVED -> new AgentOutput(SAFE_PAYMENT_CHECKPOINT_MESSAGE,
                    AgentNextAction.AWAIT_PAYMENT_APPROVAL);
            case PREPARED -> new AgentOutput(SAFE_PAYMENT_PROOF_MESSAGE,
                    AgentNextAction.AWAIT_PAYMENT_PROOF);
            case AWAITING_PROVIDER -> new AgentOutput(SAFE_PAYMENT_PROVIDER_MESSAGE,
                    AgentNextAction.AWAIT_PAYMENT_CONFIRMATION);
            case NOT_STARTED, REJECTED -> new AgentOutput(
                    safeRecoveryMessage(conversation, fiscalFormSent), AgentNextAction.AWAIT_CUSTOMER);
            case CONFIRMED -> new AgentOutput(SAFE_COMMERCIAL_RECOVERY_MESSAGE,
                    AgentNextAction.AWAIT_CUSTOMER);
        };
    }

    private static String safeRecoveryMessage(ReceptionConversation conversation, boolean fiscalFormSent) {
        if (conversation.paymentStatus() != PaymentStatus.NOT_STARTED) {
            return SAFE_COMMERCIAL_RECOVERY_MESSAGE;
        }
        return fiscalFormSent ? SAFE_FISCAL_FORM_SENT_MESSAGE : SAFE_PAYMENT_PREPARATION_MESSAGE;
    }

    private HermesSessionsGateway.HermesChatResult chatWithDelayTracking(
            String contactId, HermesSessionsGateway.HermesChatRequest request, ReceptionTurn turn) {
        ScheduledExecutorService delayExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "urbana-reception-delay-observer");
            thread.setDaemon(true);
            return thread;
        });
        AtomicBoolean chatFinished = new AtomicBoolean(false);
        AtomicBoolean delayedRecorded = new AtomicBoolean(false);
        long thresholdNanos = delayThreshold.toNanos();
        if (thresholdNanos <= 0) {
            thresholdNanos = 1;
        }
        long startedNanos = System.nanoTime();
        ScheduledFuture<?> delayMarker = delayExecutor.schedule(
                () -> {
                    if (!chatFinished.get()) {
                        markDelayedIfStillActive(turn.id(), delayedRecorded);
                    }
                },
                thresholdNanos, TimeUnit.NANOSECONDS);
        try {
            if (leases == null) {
                return hermes.chat(contactId, request, () ->
                        paidInferenceAllowed() && conversations.findByContactId(contactId)
                                .map(conversation -> !conversation.isHuman()).orElse(false));
            }
            return hermes.chat(contactId, request, () ->
                    paidInferenceAllowed() && conversations.findByContactId(contactId)
                            .map(conversation -> !conversation.isHuman()).orElse(false),
                    leases::transferCurrent);
        } finally {
            chatFinished.set(true);
            if (!delayedRecorded.get()
                    && System.nanoTime() - startedNanos >= thresholdNanos) {
                markDelayedIfStillActive(turn.id(), delayedRecorded);
            }
            delayMarker.cancel(false);
            delayExecutor.shutdownNow();
            try {
                if (!delayExecutor.awaitTermination(1, TimeUnit.SECONDS)) {
                    delayExecutor.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                delayExecutor.shutdownNow();
            }
        }
    }

    private void markDelayedIfStillActive(String turnId, AtomicBoolean delayedRecorded) {
        if (!delayedRecorded.compareAndSet(false, true)) {
            return;
        }
        try {
            ReceptionTurn current = turns.findById(turnId).orElse(null);
            if (current == null || (current.status() != ReceptionTurnStatus.QUEUED
                    && current.status() != ReceptionTurnStatus.RUNNING)) {
                return;
            }
            ReceptionTurn delayed = current.delay(clock.instant());
            if (delayed.status() != ReceptionTurnStatus.DELAYED) {
                return;
            }
            ReceptionTurn persisted = turns.save(delayed);
            if (persisted != null && persisted.status() == ReceptionTurnStatus.DELAYED) {
                metrics.recordTurn(persisted);
            }
        } catch (RuntimeException ignored) {
            // A lifecycle observation must never replace the Hermes result or
            // turn failure. The worker/reconciler remains authoritative.
        }
    }

    private void persistInteractiveServiceFact(String contactId, String serviceType,
                                               InboundConversationEvent selection) {
        List<CustomerFact> current = facts.findCurrentByContactId(contactId, selection.occurredAt());
        if (current.stream().anyMatch(fact -> "SELECTED_SERVICE".equals(fact.type())
                && serviceType.equals(fact.value())
                && selection.eventId().equals(fact.sourceMessageId())
                && fact.isConfirmedCurrentAt(selection.occurredAt()))) {
            return;
        }
        current.stream()
                .filter(fact -> "SELECTED_SERVICE".equals(fact.type())
                        && fact.isConfirmedCurrentAt(selection.occurredAt()))
                .forEach(previous -> facts.save(previous.supersede(UUID.randomUUID().toString(),
                        selection.occurredAt())));
        facts.save(CustomerFact.confirmed(contactId, "SELECTED_SERVICE", serviceType,
                selection.eventId(), selection.occurredAt()));
    }

    private TurnReceipt handleTurnFailure(List<InboundConversationEvent> events,
                                          ReceptionConversation conversation,
                                          ReceptionTurn turn,
                                          RuntimeException exception) {
        ReceptionTurn current = turns.findById(turn.id()).orElse(turn);
        if (exception instanceof HermesSessionService.SessionRecoveryException) {
            return sessionUnavailable(events.getLast(), current, exception);
        }
        if (exception instanceof HermesSessionService.RecoveredChatFailureException recovered) {
            if (!current.isTerminal()) {
                ReceptionTurn rebound = current.rebindSession(recovered.sessionId(), recovered.historyCheckpoint());
                if (rebound != current) {
                    ReceptionTurn saved = turns.save(rebound);
                    current = saved == null ? rebound : saved;
                }
            }
            return failedTurn(events, conversation, current, recovered.failure());
        }
        return failedTurn(events, conversation, current, exception);
    }

    private ReceptionTurn rebindTurnIfSessionChanged(ReceptionTurn turn, String sessionId) {
        if (sessionId == null || sessionId.isBlank() || sessionId.equals(turn.hermesSessionId())) {
            return turn;
        }
        ReceptionTurn current = turns.findById(turn.id()).orElse(turn);
        if (current.isTerminal() || current.status() == ReceptionTurnStatus.RECONCILING) {
            return current;
        }
        ReceptionTurn rebound = current.rebindSession(sessionId);
        if (rebound == current) {
            return current;
        }
        ReceptionTurn saved = turns.save(rebound);
        return saved == null ? rebound : saved;
    }

    private TurnReceipt failedTurn(List<InboundConversationEvent> events,
                                   ReceptionConversation conversation,
                                   ReceptionTurn turn,
                                   RuntimeException exception) {
        InboundConversationEvent last = events.getLast();
        List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> ledger = toolLedger(turn);
        StackTraceElement source = exception.getStackTrace().length == 0
                ? null : exception.getStackTrace()[0];
        String sourceLocation = source == null ? "unknown"
                : source.getClassName() + "." + source.getMethodName() + ":" + source.getLineNumber();
        LOGGER.warn("reception_turn_failed correlationId={} turnId={} exceptionType={} source={}",
                turn.correlationId(), turn.id(), exception.getClass().getSimpleName(), sourceLocation);
        if (exception instanceof br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException hermesFailure) {
            String failureClass = hermesFailureClass(hermesFailure);
            ReceptionTurn classified;
            TurnStatus status;
            if (hermesFailure.phase()
                    == br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesFailurePhase.POST_DISPATCH_AMBIGUOUS) {
                classified = turn.reconcile(failureClass, clock.instant());
                status = TurnStatus.RECONCILING;
            } else if (hermesFailure.retryAllowed()) {
                classified = turn.failSafeToRetry(failureClass, clock.instant());
                status = TurnStatus.FAILED_SAFE_TO_RETRY;
            } else {
                classified = turn.failTerminal(failureClass, clock.instant());
                status = TurnStatus.FAILED_TERMINAL;
            }
            turns.save(classified);
            metrics.recordTurn(classified, ledger);
            return new TurnReceipt(last.eventId(), turn.correlationId(), status, null,
                    failureClass);
        }
        if (isRetryableHermesFailure(exception)) {
            String failureClass = "HERMES_RETRYABLE_TRANSPORT";
            ReceptionTurn failed = turn.failSafeToRetry(failureClass, clock.instant());
            turns.save(failed);
            metrics.recordTurn(failed, ledger);
            return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.FAILED_SAFE_TO_RETRY,
                    null, failureClass);
        }
        String failureClass = "APPLICATION_FAILURE";
        ReceptionTurn failed = turn.failTerminal(failureClass, clock.instant());
        turns.save(failed);
        metrics.recordTurn(failed, ledger);
        return new TurnReceipt(last.eventId(), turn.correlationId(), TurnStatus.FAILED_TERMINAL,
                null, failureClass);
    }

    private List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> toolLedger(
            ReceptionTurn turn) {
        return invocations == null ? List.of() : invocations.findByTurnId(turn.id());
    }

    private void recordLeaseBlockIfApplicable(RuntimeException exception, ReceptionTurn turn) {
        if (exception instanceof ActiveTurnLeaseService.LeaseUnavailableException) {
            metrics.recordConcurrentTurnBlock(turn.correlationId(), turn.id(), turn.attempt());
        }
    }

    private boolean isRetryableTurn(ReceptionTurn turn) {
        return turn.retryAllowed()
                && (turn.status() == ReceptionTurnStatus.FAILED
                || turn.status() == ReceptionTurnStatus.FAILED_SAFE_TO_RETRY)
                && (turn.failureCode() == null || FAILED_RETRYABLE.equals(turn.failureCode())
                || turn.status() == ReceptionTurnStatus.FAILED_SAFE_TO_RETRY);
    }

    private String captureHistoryCheckpoint(String sessionId) {
        try {
            HermesSessionsGateway.HermesHistorySnapshot snapshot = hermes.historySnapshot(sessionId);
            return snapshot.stableCursor().map(cursor -> cursor + "|" + snapshot.messages().size()).orElse(null);
        } catch (RuntimeException ignored) {
            // A missing checkpoint is fail-closed during ambiguity; it must
            // never prevent the initial dispatch from being accepted.
            return null;
        }
    }

    private static String hermesFailureClass(
            br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException failure) {
        if (failure.phase()
                == br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesFailurePhase.POST_DISPATCH_AMBIGUOUS) {
            return failure.status() == 0 ? "HERMES_TIMEOUT_AFTER_DISPATCH" : "HERMES_AMBIGUOUS_AFTER_DISPATCH";
        }
        if (failure.phase()
                == br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesFailurePhase.REMOTE_TERMINAL) {
            return "HERMES_REMOTE_TERMINAL";
        }
        return "HERMES_REJECTED_BEFORE_DISPATCH";
    }

    private static TurnReceipt inProgressReceipt(InboundConversationEvent event, ReceptionTurn prior) {
        return new TurnReceipt(event.eventId(), prior.correlationId(), turnStatus(prior.status()), null,
                prior.failureClass());
    }

    private static TurnStatus turnStatus(ReceptionTurnStatus status) {
        return switch (status) {
            case QUEUED -> TurnStatus.QUEUED;
            case RUNNING -> TurnStatus.RUNNING;
            case DELAYED -> TurnStatus.DELAYED;
            case RECONCILING -> TurnStatus.RECONCILING;
            case COMPLETED -> TurnStatus.COMPLETED;
            case FAILED_SAFE_TO_RETRY -> TurnStatus.FAILED_SAFE_TO_RETRY;
            case FAILED_TERMINAL -> TurnStatus.FAILED_TERMINAL;
            case FAILED -> TurnStatus.FAILED;
            case BLOCKED_BY_HUMAN -> TurnStatus.BLOCKED_BY_HUMAN;
        };
    }

    private static boolean isRetryableHermesFailure(RuntimeException exception) {
        if (exception instanceof br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException hermesException) {
            int status = hermesException.status();
            return status == 0 || status == 429 || status >= 500;
        }
        String message = exception.getMessage();
        if (message == null) {
            return exception.getCause() instanceof java.util.concurrent.TimeoutException;
        }
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("timeout") || normalized.contains("timed out")
                || normalized.contains("temporar") || normalized.contains("connection reset")
                || normalized.contains("unavailable");
    }

    private static String briefingReissueMessage(
            BriefingLinkDeliveryService.ReissueResult result) {
        String label = result.environmentLabel();
        String target = label == null || label.isBlank() ? "" : " de " + label;
        return switch (result.outcome()) {
            case CLARIFICATION_REQUIRED -> briefingClarificationMessage(result);
            case UNKNOWN_UNIT -> briefingUnknownUnitMessage(result);
            case PAYMENT_PENDING -> "A ficha do ambiente (briefing)" + target
                    + " ainda não foi liberada. Ela fica disponível após a confirmação do pagamento.";
            case PAYMENT_UNDER_REVIEW -> "O pagamento" + target
                    + " está em conferência. A ficha do ambiente (briefing) será liberada após a confirmação.";
            case NOT_RELEASED -> "A ficha do ambiente (briefing)" + target
                    + " ainda não está disponível. A contratação desse ambiente ainda não foi concluída.";
            case UNAVAILABLE -> "Não é possível reenviar a ficha do ambiente (briefing)" + target
                    + " no momento.";
            case NO_BRIEFING -> "Ainda não há uma ficha do ambiente (briefing) liberada para reenvio "
                    + "nesta conversa.";
            case REISSUED -> "";
        };
    }

    private static String briefingClarificationMessage(
            BriefingLinkDeliveryService.ReissueResult result) {
        List<String> released = result.options();
        List<String> pending = result.pendingOptions();
        StringBuilder message = new StringBuilder();
        if (released.size() > 1) {
            message.append("Você tem mais de uma ficha do ambiente (briefing) liberada: ")
                    .append(joinPortuguese(released)).append(". ");
        } else if (released.size() == 1) {
            message.append("Encontrei mais de uma ficha do ambiente (briefing) para ")
                    .append(released.getFirst()).append(". ");
        } else {
            message.append("Encontrei mais de uma contratação com esse nome. ");
        }
        String pendingSentence = pendingOptionsSentence(pending);
        if (!pendingSentence.isEmpty()) {
            message.append(pendingSentence).append(" ");
        }
        if (!released.isEmpty()) {
            boolean needsService = released.stream().anyMatch(option -> option.contains(" ("));
            message.append("Qual delas você quer receber? Responda com o ambiente");
            if (needsService) {
                message.append(", o serviço");
            }
            message.append(" e a expressão “link da ficha do ambiente”, por exemplo: ")
                    .append(exampleBriefingRequest(released.getFirst())).append(".");
        } else {
            message.append("Qual delas você quer consultar? Responda com o ambiente, o serviço "
                    + "e a expressão “link da ficha do ambiente”.");
        }
        return message.toString();
    }

    private static String briefingUnknownUnitMessage(
            BriefingLinkDeliveryService.ReissueResult result) {
        List<String> released = result.options();
        List<String> pending = result.pendingOptions();
        StringBuilder message = new StringBuilder(
                "Não encontrei uma ficha do ambiente (briefing) para esse ambiente ou serviço.");
        if (!released.isEmpty()) {
            message.append(" Você tem ficha do ambiente (briefing) liberada para ")
                    .append(joinPortuguese(released)).append(".");
        }
        String pendingSentence = pendingOptionsSentence(pending);
        if (!pendingSentence.isEmpty()) {
            message.append(" ").append(pendingSentence);
        }
        if (!released.isEmpty()) {
            boolean needsService = released.stream().anyMatch(option -> option.contains(" ("));
            message.append(" Para receber, responda com o ambiente");
            if (needsService) {
                message.append(", o serviço");
            }
            message.append(" e a expressão “link da ficha do ambiente”, por exemplo: ")
                    .append(exampleBriefingRequest(released.getFirst())).append(".");
        } else {
            message.append(" Confira o ambiente ou o serviço e tente novamente.");
        }
        return message.toString();
    }

    private static String pendingOptionsSentence(List<String> pending) {
        if (pending.isEmpty()) {
            return "";
        }
        if (pending.size() == 1) {
            return "A ficha do ambiente (briefing) de " + pending.getFirst()
                    + " ainda aguarda a confirmação do pagamento.";
        }
        return "As fichas do ambiente (briefing) de " + joinPortuguese(pending)
                + " ainda aguardam a confirmação do pagamento.";
    }

    private static String exampleBriefingRequest(String option) {
        int separator = option.indexOf(" (");
        if (separator > 0 && option.endsWith(")")) {
            String environment = option.substring(0, separator);
            String service = option.substring(separator + 2, option.length() - 1);
            return "link da ficha do ambiente para " + environment + " com " + service;
        }
        return "link da ficha do ambiente para " + option;
    }

    private static String joinPortuguese(List<String> values) {
        if (values.size() == 1) {
            return values.getFirst();
        }
        if (values.size() == 2) {
            return values.get(0) + " e " + values.get(1);
        }
        return String.join(", ", values.subList(0, values.size() - 1))
                + " e " + values.getLast();
    }

    private ReceptionMessage appendOutbound(ReceptionConversation conversation, String eventId,
                                String correlationId, String text) {
        ReceptionMessage message = new ReceptionMessage(UUID.randomUUID().toString(),
                ReceptionEventIds.outbound(eventId, correlationId), correlationId,
                conversation.id(), conversation.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.URBA, ReceptionMessageType.TEXT, text, null, null, clock.instant());
        transcript.appendIfAbsent(message);
        return transcript.findByEventId(message.eventId()).orElse(message);
    }

    private boolean noticeOfferForTurn(ReceptionConversation conversation,
                                       List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> ledger,
                                       String message) {
        if (conversation.termsStatus() != TermsStatus.PRESENTED
                || conversation.activeTermsConsentId() != null
                || conversation.contractingUnitId() == null) {
            return false;
        }
        return termsDisclosedThisTurn(ledger, message)
                && noticePreferences.find(conversation.contactId(), conversation.contractingUnitId()).isEmpty();
    }

    private boolean termsDisclosedThisTurn(
            List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> ledger,
            String message) {
        if (message == null) {
            return false;
        }
        return TermsPresentationResources.latest(ledger)
                .map(invocation -> TermsPresentationResources.resource(invocation.resultPayload()))
                .filter(message::contains)
                .isPresent();
    }

    private ReceptionConversation recordTermsPresentationIfNeeded(ReceptionConversation conversation,
                                                                   List<br.com.urbana.connect.domain.reception.model.DomainToolInvocation> ledger,
                                                                   ReceptionTurn turn, ReceptionMessage outbound) {
        if (termsAcceptance == null || conversation.termsStatus() != TermsStatus.PRESENTED
                || conversation.activeTermsConsentId() != null || conversation.contractingUnitId() == null
                || conversation.environmentLabel() == null || conversation.environmentSourceMessageId() == null) {
            return conversation;
        }
        var invocation = TermsPresentationResources.latest(ledger);
        if (invocation.isEmpty()) return conversation;
        Object payload = invocation.get().resultPayload();
        String resource = TermsPresentationResources.resource(payload);
        if (!TermsPresentationResources.disclosed(payload, conversation.selectedService(), outbound.text())) {
            return conversation;
        }
        String version;
        try {
            version = termsAcceptance.requireApprovedVersion(conversation.selectedService(), resource);
        } catch (TermsApprovalPendingException pending) {
            return conversation;
        }
        String presentationId = "terms:" + conversation.id() + ":" + conversation.contractingUnitId()
                + ":" + invocation.get().id();
        TermsConsentAudit audit = new TermsConsentAudit(presentationId, conversation.id(), conversation.contactId(),
                turn.id(), conversation.contractingUnitId(), conversation.environmentLabel(),
                conversation.environmentSourceMessageId(), conversation.selectedService(), resource,
                version,
                invocation.get().id(), outbound.id(), outbound.createdAt(), null, null, null, null, outbound.createdAt(),
                TermsConsentStatus.PRESENTED, conversation.version(), null);
        termsAcceptance.recordPresentation(audit);
        ReceptionConversation activated = conversations.save(
                conversation.activateTermsConsent(presentationId, outbound.createdAt()));
        if (noticePreferences != null && NoticePreferenceService.containsOffer(outbound.text())) {
            try {
                noticePreferences.offer(conversation.contactId(), conversation.contractingUnitId(),
                        conversation.id(), presentationId, outbound.id(), outbound.createdAt());
            } catch (RuntimeException ignored) {
                // The terms evidence remains authoritative; a missing offer can
                // be presented again later, never inferred as permission.
            }
        }
        return activated;
    }

    /** Prevents a delayed turn from replying after a newer inbound was persisted. */
    private boolean hasNewerInboundThan(ReceptionConversation conversation, InboundConversationEvent processed) {
        return transcript.findByConversationId(conversation.id()).stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND)
                .anyMatch(message -> !message.eventId().equals(processed.eventId())
                        && message.createdAt().isAfter(processed.occurredAt()));
    }

    /**
     * The initial identity is a deterministic customer-facing invariant. Hermes
     * remains responsible for the rest of the wording, so a compliant response
     * is preserved exactly and only an omitted identity receives a short prefix.
     */
    private String ensureInitialPresentation(ReceptionConversation conversation, String text) {
        boolean hasOutbound = transcript.findByConversationId(conversation.id()).stream()
                .anyMatch(message -> message.direction() == ReceptionMessageDirection.OUTBOUND);
        if (hasOutbound || identifiesUrbaAndUrbana(text)) {
            return text;
        }
        return "Olá! Sou a Urba, assistente virtual da Urbana do Brasil. " + text;
    }

    private static boolean identifiesUrbaAndUrbana(String text) {
        if (text == null) {
            return false;
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT);
        return normalized.matches("(?s).*\\burba\\b.*")
                && normalized.contains("urbana do brasil");
    }

    private boolean paidInferenceAllowed() {
        return aiFunds == null || aiFunds.paidInferenceAllowed();
    }

    private void ensureHandoffAck(ReceptionConversation conversation, String correlationId, Instant now) {
        ensureHandoffAck(conversation, correlationId, now, StatefulDomainToolService.HUMAN_HANDOFF_ACK);
    }

    private void ensureHandoffAck(ReceptionConversation conversation, String correlationId, Instant now,
                                  String text) {
        String eventId = StatefulDomainToolService.handoffAckEventId(conversation);
        if (transcript.findByEventId(eventId).isPresent()) {
            return;
        }
        ReceptionMessage ack = new ReceptionMessage(UUID.randomUUID().toString(), eventId, correlationId,
                conversation.id(), conversation.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.URBA, ReceptionMessageType.TEXT,
                text, null, null, now);
        transcript.appendIfAbsent(ack);
    }

    private TurnReceipt duplicateReceipt(InboundConversationEvent event, ReceptionMessage inbound) {
        Optional<ReceptionTurn> prior = turns.findByInboundMessageId(inbound.id());
        if (prior.isPresent()) {
            ReceptionTurn turn = prior.get();
            return new TurnReceipt(event.eventId(), turn.correlationId(), TurnStatus.DUPLICATE,
                    turn.output(), null);
        }
        // Explicit duplicate without a durable receipt is safer than
        // fabricating an action from current state.
        return new TurnReceipt(event.eventId(), inbound.correlationId(), TurnStatus.DUPLICATE, null,
                "event already processed");
    }

    public enum TurnStatus {
        QUEUED, RUNNING, DELAYED, RECONCILING, COMPLETED, DUPLICATE,
        BLOCKED_BY_HUMAN, FAILED, FAILED_RETRYABLE, FAILED_SAFE_TO_RETRY, FAILED_TERMINAL
    }

    public record TurnReceipt(String eventId, String correlationId, TurnStatus status,
                              AgentOutput output, String error) {
        public TurnReceipt {
            require(eventId, "eventId");
            require(correlationId, "correlationId");
            Objects.requireNonNull(status, "status");
        }
    }

    public record HumanMessageReceipt(String eventId, String status, boolean duplicate, String message) { }

    public record ResumeReceipt(String resumeId, ResumeStatus status, String ownership,
                                String message, boolean duplicate, String customerMessage) { }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
    }

    public ReceptionMetrics metrics() {
        return metrics;
    }
}
