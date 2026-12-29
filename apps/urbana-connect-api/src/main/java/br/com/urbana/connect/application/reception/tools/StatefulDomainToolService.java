package br.com.urbana.connect.application.reception.tools;

import br.com.urbana.connect.application.reception.FacadeScope;
import br.com.urbana.connect.application.funds.AiFundsHandoff;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.reception.PrivateLinkDelivery;
import br.com.urbana.connect.application.reception.OrderToolException;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.application.reception.TermsApprovalPendingException;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.OrderPaymentResult;
import br.com.urbana.connect.application.payment.PixCheckoutResult;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;

import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.CustomerFactType;
import br.com.urbana.connect.domain.reception.model.FactConfidence;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.HumanHandoffIds;
import br.com.urbana.connect.domain.reception.model.HumanHandoffNotification;
import br.com.urbana.connect.domain.reception.model.IcpObservationEvent;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanHandoffNotificationGateway;
import br.com.urbana.connect.domain.reception.port.out.IcpObservationEventGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.springframework.beans.factory.annotation.Autowired;

import java.text.Normalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The six allowlisted tools mutate only authoritative Urbana state. Hermes
 * supplies intent and phrasing; it never receives a repository or raw Mongo
 * access.
 */
public final class StatefulDomainToolService implements DomainToolService {
    private static final String NOT_INFORMED = "NÃO INFORMADO";
    private static final String ENVIRONMENT = "ENVIRONMENT";
    private static final String CUSTOMER_MESSAGE = "customerMessage";
    private static final String PAYMENT_MODE = "paymentMode";
    private static final String PAYMENT_MODE_PROVIDER = "PROVIDER";
    private static final String PAYMENT_MODE_LEGACY_PROOF = "LEGACY_PROOF";
    private static final String PAYMENT_METHOD_FIELD = "paymentMethod";
    private static final String NEXT_ACCEPTANCE_FIELD = "nextAcceptanceItemNumber";
    private static final List<String> FISCAL_FIELDS = List.of("personType", "name", "taxId",
            "email", "postalCode", "street", "number", "district", "city", "state");
    private static final Pattern PROFILE_SKIP_PATTERN = Pattern.compile(
            "(?:PODE_|PREFIRO_|QUERO_|VOU_)?PULAR"
                    + "(?:_(?:PERFIL|O_PERFIL|ESSA|ESTA|ISSO|TUDO|TODAS|TODAS_AS_PERGUNTAS"
                    + "|AS_PERGUNTAS|ESSAS_PERGUNTAS|ESTAS_PERGUNTAS|PERGUNTAS|ESSA_PERGUNTA"
                    + "|ESTA_PERGUNTA|A_PERGUNTA|ESSA_ETAPA|ESTA_ETAPA|A_ETAPA|ESSA_PARTE"
                    + "|ESSA_INFORMACAO|ESSE_DADO|ESSA_RESPOSTA|RESPONDER|DE_RESPONDER"
                    + "|DA_PERGUNTA|DESSA_PERGUNTA|DESTA_PERGUNTA|O_RESTO|ESSAS|ESTAS"
                    + "|PROXIMAS_PERGUNTAS|AS_PROXIMAS_PERGUNTAS))?");
    private static final Pattern PROFILE_REFUSAL_PATTERN = Pattern.compile(
            "RECUSO(?:_(?:RESPONDER|INFORMAR|PERFIL|O_PERFIL|ESSA|ESTA|ISSO|ESSA_PERGUNTA"
                    + "|ESTA_PERGUNTA|A_PERGUNTA|RESPONDER_ESSA_PERGUNTA|RESPONDER_ESTA_PERGUNTA"
                    + "|INFORMAR_ESSE_DADO|INFORMAR_ESSA_INFORMACAO))?");

    private record Evidence(String eventId, String text) { }

    public static final String HUMAN_HANDOFF_ACK =
            "Encaminhei sua conversa para a arquiteta. Ela continua o atendimento por aqui, neste mesmo WhatsApp. "
                    + "Ainda sem previsão de horário para a resposta. Acompanhe por aqui enviando “status do atendimento”. "
                    + "O pedido segue como estava e nenhuma nova cobrança foi feita.";
    public static final String PAYMENT_PROOF_HANDOFF_ACK =
            "Recebi o comprovante. Encaminhei sua conversa para a arquiteta, que vai conferir o pagamento "
                    + "por aqui, neste mesmo WhatsApp. O pedido segue como estava e nenhuma nova cobrança foi feita.";
    private final CommercialPolicyService policy;
    private final ReceptionConversationGateway conversations;
    private final CustomerFactGateway facts;
    private final ReceptionTranscriptGateway transcript;
    private IcpObservationEventGateway icpObservations;
    private HumanHandoffNotificationGateway handoffNotifications;
    private HandoffConfirmationGateway handoffConfirmations;
    private TermsAcceptanceUseCase termsAcceptance;
    private PixCheckoutService pixCheckout;
    private FiscalDataService fiscalData;
    private FiscalFormService fiscalForms;
    private OpenOrderService openOrders;
    private MinorConsentService minorConsent;

    public StatefulDomainToolService(CommercialPolicyService policy,
                                     ReceptionConversationGateway conversations,
                                     CustomerFactGateway facts) {
        this(policy, conversations, facts, null);
    }

    public StatefulDomainToolService(CommercialPolicyService policy,
                                     ReceptionConversationGateway conversations,
                                     CustomerFactGateway facts,
                                     ReceptionTranscriptGateway transcript) {
        this(policy, conversations, facts, transcript, null, null);
    }

    public StatefulDomainToolService(CommercialPolicyService policy,
                                     ReceptionConversationGateway conversations,
                                     CustomerFactGateway facts,
                                     ReceptionTranscriptGateway transcript,
                                     IcpObservationEventGateway icpObservations) {
        this(policy, conversations, facts, transcript, icpObservations, null);
    }

    public StatefulDomainToolService(CommercialPolicyService policy,
                                     ReceptionConversationGateway conversations,
                                     CustomerFactGateway facts,
                                     ReceptionTranscriptGateway transcript,
                                     IcpObservationEventGateway icpObservations,
                                     HumanHandoffNotificationGateway handoffNotifications) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.facts = Objects.requireNonNull(facts, "facts");
        this.transcript = transcript;
        this.icpObservations = icpObservations;
        this.handoffNotifications = handoffNotifications;
    }

    @Autowired(required = false)
    void setIcpObservationEventGateway(IcpObservationEventGateway icpObservations) {
        this.icpObservations = icpObservations;
    }

    @Autowired(required = false)
    public void setHumanHandoffNotificationGateway(HumanHandoffNotificationGateway handoffNotifications) {
        this.handoffNotifications = handoffNotifications;
    }

    @Autowired(required = false)
    public void setHandoffConfirmationGateway(HandoffConfirmationGateway handoffConfirmations) {
        this.handoffConfirmations = handoffConfirmations;
    }

    @Autowired(required = false)
    public void setTermsAcceptanceUseCase(TermsAcceptanceUseCase termsAcceptance) {
        this.termsAcceptance = termsAcceptance;
    }

    @Autowired(required = false)
    public void setPixCheckoutService(PixCheckoutService pixCheckout) {
        this.pixCheckout = pixCheckout;
    }

    @Autowired(required = false)
    public void setFiscalDataService(FiscalDataService fiscalData) {
        this.fiscalData = fiscalData;
    }

    @Autowired(required = false)
    public void setFiscalFormService(FiscalFormService fiscalForms) {
        this.fiscalForms = fiscalForms;
    }

    private PrivateLinkDelivery privateLinks;

    public void setPrivateLinkDelivery(PrivateLinkDelivery privateLinks) {
        this.privateLinks = privateLinks;
    }

    @Autowired(required = false)
    public void setOpenOrderService(OpenOrderService openOrders) {
        this.openOrders = openOrders;
    }

    @Autowired(required = false)
    public void setMinorConsentService(MinorConsentService minorConsent) {
        this.minorConsent = minorConsent;
    }

    @Override
    public Map<String, Object> execute(DomainToolName toolName, String contactId, Map<String, Object> arguments) {
        throw new IllegalStateException("stateful domain tools require backend execution context");
    }

    @Override
    public Map<String, Object> execute(DomainToolName toolName, String contactId,
                                       Map<String, Object> arguments, ToolExecutionContext context) {
        Objects.requireNonNull(toolName, "toolName");
        require(contactId, "contactId");
        Objects.requireNonNull(context, "context");
        // A lease proves turn ownership, not that the conversation is still
        // automatable. Handoff is authoritative and disables all late tool
        // calls, including calls arriving while a stale lease remains alive.
        ReceptionConversation currentConversation = conversation(contactId);
        if (currentConversation.mode() == br.com.urbana.connect.domain.reception.model.ReceptionMode.HUMAN
                && toolName != DomainToolName.REQUEST_HUMAN_HANDOFF) {
            throw new DomainToolInvocationUseCase.DomainRejectionException(
                    "HUMAN_OWNS_CONVERSATION", "WAIT_FOR_HUMAN", List.of(),
                    "A arquiteta continuará este atendimento por aqui.");
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        try {
            return switch (toolName) {
                case GET_CUSTOMER_PROFILE -> profile(contactId, context.now());
                case UPDATE_CUSTOMER_FACT -> updateFact(contactId, args, context);
                case LIST_AVAILABLE_SERVICES -> listServices();
                case PREPARE_TERMS -> prepareTerms(contactId, args, context);
                case COLLECT_FISCAL_DATA -> collectFiscalData(contactId, args);
                case OPEN_MINOR_CONSENT -> openMinorConsent(contactId);
                case PREPARE_PAYMENT -> preparePayment(contactId, args, context);
                case GET_OPEN_ORDER -> getOpenOrder(contactId);
                case ADD_ORDER_ITEM -> addOrderItem(contactId, args, context);
                case CHANGE_ORDER_ITEM -> changeOrderItem(contactId, args, context);
                case REMOVE_ORDER_ITEM -> removeOrderItem(contactId, args, context);
                case PREPARE_ORDER_PAYMENT -> prepareOrderPayment(contactId, args, context);
                case REQUEST_HUMAN_HANDOFF -> handoff(contactId, args, context);
            };
        } catch (DomainToolInvocationUseCase.DomainRejectionException rejection) {
            throw rejection;
        } catch (OrderToolException rejection) {
            throw new DomainToolInvocationUseCase.DomainRejectionException(rejection.code(),
                    rejection.nextAction(), rejection.missingFields(), rejection.customerMessage());
        } catch (JointChargeCancellationRequiresReviewException review) {
            throw orderPaymentRejection(review);
        } catch (PaymentProviderUnavailableException unavailable) {
            throw new DomainToolInvocationUseCase.DomainRejectionException(
                    "PAYMENT_PROVIDER_UNAVAILABLE", "WAIT_OR_HANDOFF", List.of(),
                    "Não consegui gerar o pagamento agora. Posso tentar novamente ou chamar a arquiteta.");
        } catch (IllegalArgumentException | IllegalStateException rejection) {
            throw safeRejection(toolName, args, currentConversation, rejection);
        }
    }

    private static DomainToolInvocationUseCase.DomainRejectionException safeRejection(
            DomainToolName toolName, Map<String, Object> args, ReceptionConversation conversation,
            RuntimeException rejection) {
        return switch (toolName) {
            case PREPARE_PAYMENT -> {
                if (rejection instanceof TermsApprovalPendingException) {
                    yield termsPendingApprovalRejection();
                }
                if (rejection instanceof FiscalDataRequiredException) {
                    yield fiscalDataRequiredRejection();
                }
                if (isMissingPaymentMethod(args) || isPaymentMethodRejection(rejection)) {
                    yield paymentMethodRejection(isMissingPaymentMethod(args) ? List.of("method") : List.of());
                }
                if (isServiceSelectionRejection(rejection)) {
                    yield serviceSelectionRejection();
                }
                if (isTermsRejection(rejection) && (conversation.termsStatus()
                        != br.com.urbana.connect.domain.reception.model.TermsStatus.ACCEPTED
                        || conversation.activeTermsConsentId() == null
                        || rejection.getMessage().toLowerCase(Locale.ROOT).contains("durable terms"))) {
                    yield termsRejection();
                }
                yield new DomainToolInvocationUseCase.DomainRejectionException(
                        "BUSINESS_RULE_REJECTED", "ASK_FOR_CLARIFICATION", List.of(),
                        "Preciso confirmar uma informação antes de continuar.");
            }
            case OPEN_MINOR_CONSENT -> new DomainToolInvocationUseCase.DomainRejectionException(
                    "MINOR_CONSENT_REQUIRED", "ASK_FOR_MINOR_CONSENT", List.of(),
                    "Preciso enviar o termo de consentimento do responsável legal antes de continuar.");
            case PREPARE_TERMS -> {
                if (rejection instanceof TermsApprovalPendingException) {
                    yield termsPendingApprovalRejection();
                }
                if (rejection.getMessage() != null && rejection.getMessage().contains("environment")) {
                    yield new DomainToolInvocationUseCase.DomainRejectionException(
                            "ENVIRONMENT_NOT_CONFIRMED", "ASK_FOR_ENVIRONMENT", List.of("environment"),
                            "Para preparar os termos, preciso confirmar qual ambiente você deseja contratar.");
                }
                yield new DomainToolInvocationUseCase.DomainRejectionException(
                        "SERVICE_NOT_CONFIRMED", "CONFIRM_SERVICE", List.of("serviceType"),
                        "Preciso confirmar o serviço escolhido antes de apresentar os termos.");
            }
            case COLLECT_FISCAL_DATA -> {
                if (rejection instanceof FiscalDataTooEarlyException) {
                    yield new DomainToolInvocationUseCase.DomainRejectionException(
                            "FISCAL_DATA_TOO_EARLY", "ASK_FOR_CLEAR_ACCEPTANCE", List.of(),
                            "Antes dos dados fiscais, preciso do seu aceite claro dos termos.");
                }
                if (rejection instanceof FiscalDataLockedException) {
                    yield new DomainToolInvocationUseCase.DomainRejectionException(
                            "FISCAL_DATA_LOCKED", "WAIT_OR_HANDOFF", List.of(),
                            "Os dados fiscais deste pedido já foram registrados. Para corrigir, "
                                    + "vou chamar a arquiteta.");
                }
                yield new DomainToolInvocationUseCase.DomainRejectionException(
                        "FISCAL_DATA_INVALID", "ASK_FOR_FISCAL_DATA", FISCAL_FIELDS,
                        "Preciso conferir os dados fiscais para continuar.");
            }
            case UPDATE_CUSTOMER_FACT -> new DomainToolInvocationUseCase.DomainRejectionException(
                    "CUSTOMER_INFORMATION_INVALID", "ASK_FOR_CLARIFICATION", List.of(),
                    "Preciso confirmar essa informação antes de continuar.");
            case PREPARE_ORDER_PAYMENT -> orderPaymentRejection(rejection);
            case GET_OPEN_ORDER, ADD_ORDER_ITEM, CHANGE_ORDER_ITEM, REMOVE_ORDER_ITEM ->
                    new DomainToolInvocationUseCase.DomainRejectionException(
                            "ORDER_NOT_AVAILABLE", "ASK_FOR_CLARIFICATION", List.of(),
                            "Não consegui consultar o pedido agora. Posso tentar novamente.");
            case REQUEST_HUMAN_HANDOFF -> new DomainToolInvocationUseCase.DomainRejectionException(
                    "HANDOFF_REASON_REQUIRED", "ASK_FOR_HANDOFF_REASON", List.of("reason"),
                    "Posso chamar a arquiteta assim que você confirmar que deseja o atendimento humano.");
            default -> new DomainToolInvocationUseCase.DomainRejectionException(
                    "BUSINESS_RULE_REJECTED", "ASK_FOR_CLARIFICATION", List.of(),
                    "Preciso confirmar uma informação antes de continuar.");
        };
    }

    private static DomainToolInvocationUseCase.DomainRejectionException paymentMethodRejection(
            List<String> missingFields) {
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "PAYMENT_METHOD_INVALID", "ASK_FOR_PAYMENT_METHOD", missingFields,
                "Para continuar, você prefere realizar o pagamento via PIX ou cartão de crédito?");
    }

    private static DomainToolInvocationUseCase.DomainRejectionException orderPaymentRejection(
            RuntimeException rejection) {
        if (rejection instanceof TermsApprovalPendingException) {
            return termsPendingApprovalRejection();
        }
        if (rejection instanceof JointChargeCancellationRequiresReviewException) {
            return new DomainToolInvocationUseCase.DomainRejectionException(
                    "CHARGE_CANCELLATION_REQUIRES_REVIEW", "WAIT_OR_HANDOFF", List.of(),
                    "Não consegui desativar a cobrança anterior com segurança. Vou encaminhar "
                            + "para a arquiteta conferir antes de gerar outra cobrança.");
        }
        if (rejection instanceof FiscalDataRequiredException) {
            return fiscalDataRequiredRejection();
        }
        String message = rejection.getMessage() == null ? ""
                : rejection.getMessage().toLowerCase(Locale.ROOT);
        if (message.contains("already released")) {
            return new DomainToolInvocationUseCase.DomainRejectionException(
                    "PAYMENT_ALREADY_CONFIRMED", "NONE", List.of(),
                    "O pagamento deste pedido já foi confirmado e as fichas do ambiente (briefing) estão liberadas.");
        }
        if (message.contains("human review") || message.contains("review before")) {
            return new DomainToolInvocationUseCase.DomainRejectionException(
                    "PAYMENT_REVIEW", "WAIT_OR_HANDOFF", List.of(),
                    "O pagamento precisa de uma conferência antes de continuar.");
        }
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "BUSINESS_RULE_REJECTED", "ASK_FOR_CLARIFICATION", List.of(),
                "Preciso confirmar uma informação do pedido antes de continuar.");
    }

    private static DomainToolInvocationUseCase.DomainRejectionException fiscalDataRequiredRejection() {
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "FISCAL_DATA_REQUIRED", "ASK_FOR_FISCAL_DATA", FISCAL_FIELDS,
                "Antes de gerar o pagamento, preciso dos dados fiscais em um único bloco: "
                        + "nome ou razão social, CPF ou CNPJ, e-mail e endereço com CEP.");
    }

    private static DomainToolInvocationUseCase.DomainRejectionException termsRejection() {
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "TERMS_NOT_ACCEPTED", "ASK_FOR_CLEAR_ACCEPTANCE", List.of(),
                "Antes do pagamento, preciso do seu aceite claro dos termos.");
    }

    private static DomainToolInvocationUseCase.DomainRejectionException termsPendingApprovalRejection() {
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "TERMS_PENDING_APPROVAL", "WAIT_OR_HANDOFF", List.of(),
                "Os termos deste serviço ainda estão em revisão e não podem ser aceitos como contrato definitivo. "
                        + "A arquiteta pode orientar a contratação.");
    }

    private static DomainToolInvocationUseCase.DomainRejectionException serviceSelectionRejection() {
        return new DomainToolInvocationUseCase.DomainRejectionException(
                "SERVICE_NOT_CONFIRMED", "CONFIRM_SERVICE", List.of("serviceType"),
                "Preciso confirmar o serviço escolhido antes de continuar.");
    }

    private static boolean isMissingPaymentMethod(Map<String, Object> args) {
        Object method = args.get("method");
        return method == null || method.toString().isBlank();
    }

    private static boolean isPaymentMethodRejection(RuntimeException rejection) {
        String message = rejection.getMessage();
        return message != null && message.toLowerCase(Locale.ROOT).contains("payment method");
    }

    private static boolean isServiceSelectionRejection(RuntimeException rejection) {
        String message = rejection.getMessage();
        if (message == null) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("service does not match")
                || normalized.contains("service is not present")
                || normalized.contains("service must be selected")
                || normalized.contains("catalog item")
                || normalized.contains("servicetype");
    }

    private static boolean isTermsRejection(RuntimeException rejection) {
        String message = rejection.getMessage();
        if (message == null) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("terms") || normalized.contains("acceptance");
    }

    private Map<String, Object> profile(String contactId, Instant now) {
        List<CustomerFact> current = facts.findCurrentByContactId(contactId, now);
        return Map.of("facts", current, "missingIcpFields", policy.missingIcpFields(current, now),
                "previousServices", current.stream().filter(f -> "SELECTED_SERVICE".equalsIgnoreCase(f.type()))
                        .map(CustomerFact::value).toList());
    }

    private Map<String, Object> updateFact(String contactId, Map<String, Object> args,
                                            ToolExecutionContext context) {
        String type = canonicalFactType(stringArg(args, "factType"));
        if (!CustomerFactType.isAllowed(type)) {
            throw new IllegalArgumentException("fact type is not allowlisted: " + type);
        }
        String value = canonicalFactValue(type, stringArg(args, "value"));
        FactConfidence requestedConfidence = confidence(args);
        FactConfidence confidence = requestedConfidence;
        Instant now = context.now();
        ReceptionConversation conversation = conversation(contactId);
        String sourceMessageId = sourceMessageIdFor(type, value, context);
        String sourceText = sourceText(sourceMessageId);
        if (isNotInformedValue(value)) {
            // A refusal is a valid terminal answer for optional ICP fields,
            // but it is not a real contracting environment. Keeping it
            // tentative prevents the sentinel from creating a commercial
            // unit or unlocking terms.
            confidence = ENVIRONMENT.equals(type)
                    ? FactConfidence.TENTATIVE
                    : FactConfidence.CONFIRMED;
        } else if (requestedConfidence == FactConfidence.CONFIRMED
                && !explicitlySupports(type, value, sourceText)) {
            // A model cannot turn an unsupported claim into a confirmed fact.
            // Preserve the observation as tentative for a later confirmation.
            confidence = FactConfidence.TENTATIVE;
        }
        List<CustomerFact> current = facts.findCurrentByContactId(contactId, now);
        CustomerFact newFact = new CustomerFact(contactId, type, value, confidence,
                sourceMessageId, now);
        current.stream().filter(f -> type.equalsIgnoreCase(f.type()) && f.supersededBy() == null)
                .forEach(previous -> facts.save(previous.supersede(newFact.id(), now)));
        CustomerFact saved = facts.save(newFact);
        if ("SELECTED_SERVICE".equals(type)) {
            conversations.save(policy.selectService(conversation, value, now));
        }
        if (ENVIRONMENT.equals(type) && saved.confidence() == FactConfidence.CONFIRMED
                && !isNotInformedValue(saved.value())) {
            String unitId = conversation.contractingUnitId();
            String unitSource = conversation.environmentSourceMessageId();
            boolean sameEnvironment = unitId != null && unitSource != null
                    && conversation.environmentLabel() != null
                    && normalizeEnvironment(conversation.environmentLabel())
                            .equals(normalizeEnvironment(saved.value()));
            if (!sameEnvironment) {
                unitId = contractingUnitId(conversation.id(), sourceMessageId, saved.value());
                unitSource = sourceMessageId;
            }
            conversations.save(conversation.bindContractingUnit(unitId, saved.value(), unitSource, now));
        }
        return Map.of("status", "RECORDED", "factType", saved.type(), "value", saved.value(),
                "confidence", saved.confidence().name());
    }

    private Map<String, Object> listServices() {
        List<Map<String, Object>> values = policy.services().stream().map(service -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("serviceType", service.serviceType());
            value.put("name", service.name());
            value.put("description", service.description());
            value.put("price", service.price().toPlainString());
            value.put("scope", service.scope());
            value.put("areaRule", service.areaRule().description());
            value.put("deliverables", service.deliverables());
            value.put("process", service.process());
            value.put("responsibilities", service.responsibilities());
            value.put("exclusions", service.exclusions());
            value.put("support", service.support());
            value.put("resources", Map.of("terms", service.termsUrl(), "payment", service.paymentUrl(),
                    "briefing", service.briefingUrl()));
            return value;
        }).toList();
        return Map.of("services", values);
    }

    private Map<String, Object> prepareTerms(String contactId, Map<String, Object> args,
                                              ToolExecutionContext context) {
        if (openOrders != null && !openOrders.get(contactId).items().isEmpty()) {
            throw new OrderToolException("ORDER_TERMS_REQUIRED", "PREPARE_ORDER_PAYMENT", List.of(),
                    "Os termos precisam ser apresentados pelo pedido em aberto, item a item.");
        }
        Instant now = context.now();
        ReceptionConversation conversation = conversation(contactId);
        if (conversation.contractingUnitId() == null || conversation.environmentLabel() == null
                || conversation.environmentSourceMessageId() == null) {
            throw new IllegalStateException("environment must be explicitly bound before terms");
        }
        String requested = stringArg(args, "serviceType");
        String canonicalRequested = policy.service(requested).serviceType();
        if (FacadeScope.applies(canonicalRequested)) {
            throw new OrderToolException("FACADE_ORDER_REQUIRED", "GET_OPEN_ORDER", List.of(),
                    "Vamos confirmar as unidades de Fachada e o total no resumo do pedido antes do aceite.");
        }
        if (conversation.selectedService() == null) {
            conversation = conversations.save(policy.selectService(conversation, canonicalRequested, now));
        } else if (!conversation.selectedService().equalsIgnoreCase(canonicalRequested)) {
            throw new IllegalStateException("service does not match the selected catalog item");
        }
        List<CustomerFact> currentFacts = facts.findCurrentByContactId(contactId, now);
        boolean firstTermsPresentation = conversation.termsStatus()
                == br.com.urbana.connect.domain.reception.model.TermsStatus.NOT_PRESENTED
                || conversation.termsStatus()
                == br.com.urbana.connect.domain.reception.model.TermsStatus.DECLINED;
        if (firstTermsPresentation) {
            recordIcpSkippedBeforeTerms(conversation, currentFacts, context);
        }
        ReceptionConversation presented = policy.presentTerms(conversation, facts.findByContactId(contactId), now);
        conversations.save(presented);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "PRESENTED");
        result.put("serviceType", presented.selectedService());
        result.put("url", policy.termsUrl(presented.selectedService()));
        return result;
    }

    private Map<String, Object> collectFiscalData(String contactId, Map<String, Object> args) {
        if (fiscalForms == null || privateLinks == null) {
            throw new IllegalStateException("fiscal data collection is unavailable");
        }
        ReceptionConversation conversation = conversation(contactId);
        OpenOrderService.OrderView order = openOrders == null ? null : openOrders.get(contactId);
        boolean checkout = order != null && !order.items().isEmpty();
        if (checkout && !order.allAccepted()) {
            throw new OrderToolException("FISCAL_DATA_TOO_EARLY", "PREPARE_ORDER_PAYMENT", List.of(),
                    "Antes dos dados fiscais, preciso do seu aceite dos termos de cada item do pedido.");
        }
        PaymentMethod paymentMethod = args.containsKey(PAYMENT_METHOD_FIELD)
                ? PaymentMethod.from(stringArg(args, PAYMENT_METHOD_FIELD)) : null;
        if (checkout && paymentMethod == null) {
            throw paymentMethodRejection(List.of(PAYMENT_METHOD_FIELD));
        }
        FiscalFormService.Link link = checkout
                ? fiscalForms.open(contactId, conversation.id(), order.orderId(), order.revision(), paymentMethod)
                : fiscalForms.open(contactId, conversation.id());
        privateLinks.send(conversation, PrivateLinkDelivery.Kind.FISCAL,
                link.pageUrl(), link.verificationCode(), link.expiresAt());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "PENDING");
        payload.put("nextAction", "COMPLETE_FISCAL_FORM");
        if (checkout) {
            payload.put(PAYMENT_METHOD_FIELD, paymentMethod.providerBillingType());
            String nextStep = paymentMethod == PaymentMethod.PIX
                    ? "Você pode gerar o QR Code e o Copia e Cola na mesma página."
                    : "Depois de registrar os dados, volte a esta conversa para receber o link de cartão.";
            payload.put(CUSTOMER_MESSAGE,
                    "Enviei o link e o código em duas mensagens nesta conversa. Confira o pedido no link "
                            + "antes de preencher os dados fiscais. " + nextStep);
        } else {
            payload.put(CUSTOMER_MESSAGE,
                    "O link e o código já foram enviados em mensagens separadas. Os dados fiscais "
                            + "não passam pelo atendimento automático; depois do envio, posso gerar o Pix ou o link de cartão.");
        }
        return payload;
    }

    private Map<String, Object> openMinorConsent(String contactId) {
        if (minorConsent == null || privateLinks == null) {
            throw new IllegalStateException("minors consent is unavailable");
        }
        ReceptionConversation conversation = conversation(contactId);
        long revision = openOrders == null ? conversation.version() : openOrders.get(contactId).revision();
        MinorConsentService.OpenResult result = minorConsent.open(contactId, conversation.id(), revision);
        privateLinks.send(conversation, PrivateLinkDelivery.Kind.MINOR_CONSENT,
                result.pageUrl(), result.verificationCode(), result.request().expiresAt());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "PENDING");
        payload.put(CUSTOMER_MESSAGE,
                 "O link e o código já foram enviados em mensagens separadas para o responsável "
                        + "legal ler o termo e registrar o consentimento. A cobrança só pode ser "
                        + "gerada depois desse aceite.");
        return payload;
    }

    private Map<String, Object> preparePayment(String contactId, Map<String, Object> args,
                                                ToolExecutionContext context) {
        Instant now = context.now();
        ReceptionConversation conversation = conversation(contactId);
        String serviceType = stringArg(args, "serviceType");
        String canonicalServiceType = policy.service(serviceType).serviceType();
        if (conversation.selectedService() == null
                || !conversation.selectedService().equalsIgnoreCase(canonicalServiceType)) {
            throw new IllegalStateException("service does not match the selected catalog item");
        }
        if (FacadeScope.applies(canonicalServiceType)) {
            throw new OrderToolException("FACADE_ORDER_REQUIRED", "GET_OPEN_ORDER", List.of(),
                    "Vamos confirmar as unidades de Fachada e o total no resumo do pedido antes do aceite.");
        }
        if (conversation.termsStatus() != br.com.urbana.connect.domain.reception.model.TermsStatus.ACCEPTED
                || conversation.activeTermsConsentId() == null) {
            throw new IllegalStateException("payment requires accepted terms with durable consent evidence");
        }
        if (termsAcceptance == null) {
            throw new IllegalStateException("durable terms acceptance evidence is unavailable");
        }
        termsAcceptance.requireAcceptedEvidence(conversation);
        String method = stringArg(args, "method");
        if (pixCheckout != null && pixCheckout.enabled() && fiscalData != null) {
            fiscalData.requireReady(conversation);
        }
        if (pixCheckout != null && pixCheckout.enabled() && isHostedCheckoutMethod(method)) {
            return pixCheckoutResult(conversation, pixCheckout.createOrResume(conversation, method, now));
        }
        ReceptionConversation prepared = policy.preparePayment(conversation, facts.findByContactId(contactId),
                method, now);
        if (prepared != conversation) {
            conversations.save(prepared);
        }
        return paymentPreparationResult(prepared, conversation.paymentStatus());
    }

    private Map<String, Object> pixCheckoutResult(ReceptionConversation conversation,
                                                  PixCheckoutResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        boolean creditCard = PaymentMethod.CREDIT_CARD.matchesProviderBillingType(result.billingType());
        payload.put(PAYMENT_MODE, PAYMENT_MODE_PROVIDER);
        if ("RELEASED".equals(result.status())) {
            payload.put("status", "CONFIRMED");
            payload.put("nextAction", "NONE");
            payload.put(CUSTOMER_MESSAGE, "O pagamento já foi confirmado e a ficha do ambiente (briefing) está liberada.");
        } else if (result.requiresHumanReview()) {
            payload.put("status", "PAYMENT_REVIEW");
            payload.put("nextAction", "WAIT_OR_HANDOFF");
            payload.put(CUSTOMER_MESSAGE, "O pagamento precisa de uma conferência antes de continuar.");
        } else {
            payload.put("status", "AWAITING_PAYMENT");
            payload.put("nextAction", "AWAIT_PAYMENT_CONFIRMATION");
            payload.put(CUSTOMER_MESSAGE, creditCard
                    ? "Link de pagamento por cartão gerado. A confirmação é automática; a ficha do ambiente (briefing) "
                    + "será liberada após a confirmação integral da cobrança."
                    : "Pix gerado. A confirmação é automática; a ficha do ambiente (briefing) será "
                    + "liberada após o pagamento integral da cobrança.");
        }
        payload.put("serviceType", conversation.selectedService());
        payload.put("amount", result.amount().toPlainString());
        putIfNotNull(payload, PAYMENT_METHOD_FIELD, result.billingType());
        putIfNotNull(payload, "paymentUrl", result.invoiceUrl());
        putIfNotNull(payload, "pixPayload", result.pixPayload());
        putIfNotNull(payload, "pixExpiresAt", result.pixExpiresAt() == null ? null
                : result.pixExpiresAt().toString());
        return payload;
    }

    private static boolean isHostedCheckoutMethod(String method) {
        try {
            PaymentMethod.from(method);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private Map<String, Object> paymentPreparationResult(ReceptionConversation conversation,
                                                         PaymentStatus previousStatus) {
        if (previousStatus == PaymentStatus.NOT_STARTED || previousStatus == PaymentStatus.REJECTED) {
            return Map.of("status", "PREPARED", "serviceType", conversation.selectedService(),
                    "instruction", policy.paymentUrl(conversation.selectedService()),
                    "nextAction", "AWAIT_PAYMENT_PROOF", PAYMENT_MODE, PAYMENT_MODE_LEGACY_PROOF,
                    CUSTOMER_MESSAGE, "Pagamento preparado. No link da POC, que é uma simulação, considere 1 serviço para cada ambiente contratado. Depois do pagamento, envie o comprovante por aqui.");
        }
        return switch (conversation.paymentStatus()) {
            case PREPARED -> Map.of("status", "ALREADY_PREPARED", "serviceType", conversation.selectedService(),
                    "nextAction", "AWAIT_PAYMENT_PROOF", PAYMENT_MODE, PAYMENT_MODE_LEGACY_PROOF,
                    CUSTOMER_MESSAGE, "O pagamento já foi preparado. Aguardo o comprovante por aqui.");
            case PROOF_RECEIVED -> Map.of("status", "PROOF_RECEIVED", "serviceType", conversation.selectedService(),
                    "nextAction", "AWAIT_PAYMENT_APPROVAL", PAYMENT_MODE, PAYMENT_MODE_LEGACY_PROOF,
                    CUSTOMER_MESSAGE, "O comprovante já foi recebido e aguarda validação humana.");
            case AWAITING_PROVIDER -> Map.of("status", "AWAITING_PAYMENT",
                    "serviceType", conversation.selectedService(),
                    "nextAction", "AWAIT_PAYMENT_CONFIRMATION", PAYMENT_MODE, PAYMENT_MODE_PROVIDER,
                    CUSTOMER_MESSAGE, "O Pix já foi gerado. A confirmação é automática; a ficha do ambiente (briefing) será "
                            + "liberada após o pagamento integral da cobrança.");
            case CONFIRMED -> Map.of("status", "CONFIRMED", "serviceType", conversation.selectedService(),
                    "nextAction", "NONE",
                    CUSTOMER_MESSAGE, pixCheckout != null && pixCheckout.enabled()
                            ? "O pagamento já foi confirmado e a ficha do ambiente (briefing) está liberada."
                            : "O pagamento já foi confirmado pela arquiteta.");
            case NOT_STARTED, REJECTED -> Map.of("status", conversation.paymentStatus().name(),
                    "serviceType", conversation.selectedService(), "nextAction", "NONE",
                    PAYMENT_MODE, PAYMENT_MODE_LEGACY_PROOF,
                    CUSTOMER_MESSAGE, "Preciso confirmar essa etapa antes de continuar.");
        };
    }

    private Map<String, Object> getOpenOrder(String contactId) {
        OpenOrderService.Consultation consultation = orderService().consult(contactId);
        OpenOrderService.OrderView order = consultation.order();
        Map<String, Object> payload = orderPayload(consultation.state().name(), order);
        if (consultation.state() == OpenOrderService.OrderState.PAID) {
            payload.remove(NEXT_ACCEPTANCE_FIELD);
            payload.put("nextAction", "OFFER_NEW_CONTRACT");
            payload.put(CUSTOMER_MESSAGE,
                    "Esse pedido já foi pago. Uma nova contratação fica em outro pedido, sem alterar o anterior.");
            return payload;
        }
        if (consultation.state() == OpenOrderService.OrderState.PAYMENT_PENDING) {
            payload.remove(NEXT_ACCEPTANCE_FIELD);
            payload.put("nextAction", "CHECK_PAYMENT_STATUS");
            payload.put(CUSTOMER_MESSAGE,
                    "Já existe uma cobrança para esse pedido. Vamos conferir a situação antes de prosseguir. Não pague novamente.");
            return payload;
        }
        if (order.items().isEmpty()) {
            payload.put("nextAction", "ASK_FOR_ITEM");
            payload.put(CUSTOMER_MESSAGE,
                    "O pedido ainda não tem itens. Me diga o serviço e o ambiente que você quer incluir.");
        } else if (order.allAccepted()) {
            payload.put("nextAction", "ASK_FOR_PAYMENT_METHOD");
            payload.put(CUSTOMER_MESSAGE,
                    "O resumo está pronto e todos os itens têm aceite. Você prefere pagar via PIX ou cartão de crédito?");
        } else {
            payload.put("nextAction", "REQUEST_TERMS_ACCEPTANCE");
            payload.put(CUSTOMER_MESSAGE,
                    "Aqui está a lista numerada do pedido. Antes do pagamento, vou pedir o aceite dos termos item a item.");
        }
        return payload;
    }

    private Map<String, Object> addOrderItem(String contactId, Map<String, Object> args,
                                             ToolExecutionContext context) {
        String requested = optionalStringArg(args, "serviceType");
        if (requested == null) {
            throw OrderToolException.serviceRequired();
        }
        CommercialPolicyService.ServiceFixture service = serviceFixture(requested);
        ReceptionConversation conversation = conversation(contactId);
        requireServiceEvidence(service.serviceType(), conversation, context);
        String environment = optionalStringArg(args, "environment");
        if (environment == null) {
            throw OrderToolException.environmentRequired();
        }
        if (FacadeScope.applies(service.serviceType())) {
            FacadeScope.requireUnit(service.serviceType(), environment);
        }
        String sourceMessageId = verifiedEnvironmentSource(environment, service.serviceType(),
                conversation, context);
        String unitId = OpenOrderService.contractingUnitId(conversation.id(), sourceMessageId,
                environment);
        String orderIntent = optionalStringArg(args, "orderIntent");
        OpenOrderService.OrderView order = orderService().addItem(contactId,
                new OpenOrderService.ItemRequest(service.serviceType(), service.name(), environment,
                        sourceMessageId, unitId), orderIntent, context.now());
        Map<String, Object> payload = orderPayload("ITEM_ADDED", order);
        payload.put("newPurchase", order.newPurchase());
        payload.put(CUSTOMER_MESSAGE, order.newPurchase()
                ? "Criei um novo pedido para esta contratação. O pedido anterior segue como estava, "
                    + "sem alterações. Este é o novo resumo:\n" + order.summary()
                    + "\nSe quiser mudar algo, me diga o número do item."
                : "Adicionei o item ao pedido. Este é o resumo atualizado:\n"
                    + order.summary()
                    + "\nSe quiser mudar algo, me diga o número do item.");
        return payload;
    }

    private Map<String, Object> changeOrderItem(String contactId, Map<String, Object> args,
                                                ToolExecutionContext context) {
        int itemNumber = itemNumberArg(args);
        String requested = optionalStringArg(args, "serviceType");
        String environment = optionalStringArg(args, "environment");
        if (requested == null && environment == null) {
            throw OrderToolException.changeAmbiguous();
        }
        ReceptionConversation conversation = conversation(contactId);
        String serviceType = null;
        String serviceName = null;
        if (requested != null) {
            CommercialPolicyService.ServiceFixture service = serviceFixture(requested);
            requireServiceEvidence(service.serviceType(), conversation, context);
            serviceType = service.serviceType();
            serviceName = service.name();
        }
        String sourceMessageId = null;
        String unitId = null;
        if (environment != null) {
            sourceMessageId = verifiedEnvironmentSource(environment, serviceType, conversation, context);
            unitId = OpenOrderService.contractingUnitId(conversation.id(), sourceMessageId,
                    environment);
        }
        OpenOrderService.OrderView order = orderService().changeItem(contactId, itemNumber,
                serviceType, serviceName, environment, sourceMessageId, unitId, context.now());
        Map<String, Object> payload = orderPayload("ITEM_CHANGED", order);
        payload.put(CUSTOMER_MESSAGE, "Atualizei o item " + itemNumber
                + ". O resumo mudou e os aceites anteriores não valem mais:\n" + order.summary()
                + "\nVou pedir novo aceite por item antes do pagamento.");
        return payload;
    }

    private Map<String, Object> removeOrderItem(String contactId, Map<String, Object> args,
                                                ToolExecutionContext context) {
        int itemNumber = itemNumberArg(args);
        OpenOrderService.OrderView order = orderService().removeItem(contactId, itemNumber,
                context.now());
        Map<String, Object> payload = orderPayload("ITEM_REMOVED", order);
        payload.put(CUSTOMER_MESSAGE, "Removi o item " + itemNumber
                + " do pedido. Este é o resumo atualizado:\n" + order.summary()
                + "\nSe a lista mudou, os aceites anteriores precisam ser refeitos.");
        return payload;
    }

    private Map<String, Object> prepareOrderPayment(String contactId, Map<String, Object> args,
                                                    ToolExecutionContext context) {
        String method = optionalStringArg(args, "method");
        if (method == null) {
            throw OrderToolException.paymentMethodInvalid(true);
        }
        OpenOrderService.PaymentOutcome outcome = orderService().preparePayment(contactId, method,
                context.now());
        Map<String, Object> payload = orderPayload(outcome.status(), outcome.order());
        payload.put("priceChanged", outcome.priceChanged());
        if (outcome.payment() == null) {
            payload.put("nextAction", "REQUEST_TERMS_ACCEPTANCE");
            putIfNotNull(payload, "itemNumber", outcome.itemNumber());
            putIfNotNull(payload, "termsUrl", outcome.termsUrl());
            payload.put(CUSTOMER_MESSAGE, outcome.customerMessage());
            return payload;
        }
        OrderPaymentResult payment = outcome.payment();
        payload.put("mode", payment.mode());
        payload.put(PAYMENT_MODE, PAYMENT_MODE_PROVIDER);
        payload.put("chargeId", payment.chargeId());
        putIfNotNull(payload, "providerChargeId", payment.providerChargeId());
        putIfNotNull(payload, "amount", payment.amount() == null ? null
                : payment.amount().toPlainString());
        putIfNotNull(payload, PAYMENT_METHOD_FIELD, payment.billingType());
        putIfNotNull(payload, "paymentUrl", payment.invoiceUrl());
        putIfNotNull(payload, "pixPayload", payment.pixPayload());
        putIfNotNull(payload, "pixExpiresAt", payment.pixExpiresAt() == null ? null
                : payment.pixExpiresAt().toString());
        payload.put("items", paymentItems(payment));
        if (payment.released()) {
            payload.put("status", "CONFIRMED");
            payload.put("nextAction", "NONE");
        } else if (payment.requiresHumanReview()) {
            payload.put("status", "PAYMENT_REVIEW");
            payload.put("nextAction", "WAIT_OR_HANDOFF");
        } else {
            payload.put("status", "AWAITING_PAYMENT");
            payload.put("nextAction", "AWAIT_PAYMENT_CONFIRMATION");
        }
        payload.put(CUSTOMER_MESSAGE, outcome.customerMessage());
        return payload;
    }

    private List<Map<String, Object>> paymentItems(OrderPaymentResult payment) {
        return payment.items().stream().map(item -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("number", item.number());
            value.put("serviceType", item.serviceType());
            value.put("serviceName", item.serviceName());
            value.put("environment", item.environmentLabel());
            value.put("price", item.amount() == null ? null : item.amount().toPlainString());
            value.put("released", item.released());
            putIfNotNull(value, "briefingUrl", item.briefingUrl());
            return value;
        }).toList();
    }

    private Map<String, Object> orderPayload(String status, OpenOrderService.OrderView order) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status);
        payload.put("summary", order.summary());
        payload.put("total", order.total().toPlainString());
        payload.put("allAccepted", order.allAccepted());
        payload.put("revision", order.revision());
        putIfNotNull(payload, NEXT_ACCEPTANCE_FIELD, order.nextAcceptanceItemNumber());
        payload.put("items", order.items().stream().map(item -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("number", item.number());
            value.put("itemId", item.itemId());
            value.put("serviceType", item.serviceType());
            value.put("serviceName", item.serviceName());
            value.put("environment", item.environmentLabel());
            value.put("price", item.amount().toPlainString());
            value.put("accepted", item.accepted());
            putIfNotNull(value, "termsPresentationId", item.termsPresentationId());
            putIfNotNull(value, "acceptedAt", item.acceptedAt() == null ? null
                    : item.acceptedAt().toString());
            return value;
        }).toList());
        return payload;
    }

    private OpenOrderService orderService() {
        if (openOrders == null) {
            throw new IllegalStateException("open order tools are unavailable");
        }
        return openOrders;
    }

    private CommercialPolicyService.ServiceFixture serviceFixture(String requested) {
        try {
            return policy.service(requested);
        } catch (IllegalArgumentException invalid) {
            throw new OrderToolException("SERVICE_NOT_CONFIRMED", "CONFIRM_SERVICE",
                    List.of("serviceType"),
                    "Preciso confirmar qual serviço você quer incluir neste pedido.");
        }
    }

    private void requireServiceEvidence(String serviceType, ReceptionConversation conversation,
                                        ToolExecutionContext context) {
        boolean currentSupport = currentEvidence(context).stream()
                .anyMatch(candidate -> servicePositivelyMentioned(serviceType, candidate.text()));
        if (currentSupport) {
            return;
        }
        if (currentTurnAllowsHumanService(context, serviceType)
                && pertinentHumanEvaluation(conversation, context, serviceType).stream()
                        .anyMatch(candidate -> servicePositivelyMentioned(serviceType, candidate.text()))) {
            return;
        }
        throw new OrderToolException("SERVICE_NOT_CONFIRMED", "CONFIRM_SERVICE",
                List.of("serviceType"),
                "Preciso confirmar qual serviço você quer incluir neste ambiente.");
    }

    private static boolean serviceMentioned(String serviceType, String source) {
        if (source == null || source.isBlank()) {
            return false;
        }
        String normalizedSource = normalizeEvidence(source);
        String normalizedType = normalizeEvidence(serviceType.replace('_', ' '));
        if (containsWholePhrase(normalizedSource, normalizedType)) {
            return true;
        }
        for (String token : normalizedType.split(" ")) {
            if (token.length() > 3 && !"decor".equals(token)
                    && containsWholePhrase(normalizedSource, token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean servicePositivelyMentioned(String serviceType, String source) {
        if (source == null || source.isBlank()) {
            return false;
        }
        return positiveClauses(source).stream()
                .anyMatch(clause -> serviceMentioned(serviceType, clause));
    }

    private static List<String> positiveClauses(String source) {
        List<String> clauses = new ArrayList<>();
        for (String candidate : source.split("[.!?;,\\n]+")) {
            String trimmed = candidate.trim();
            if (!trimmed.isEmpty() && !containsNegation(normalizeEvidence(trimmed))) {
                clauses.add(trimmed);
            }
        }
        return clauses;
    }

    private String verifiedEnvironmentSource(String environment, String serviceType,
                                             ReceptionConversation conversation,
                                             ToolExecutionContext context) {
        String currentSource = currentEvidence(context).stream()
                .filter(candidate -> explicitlySupports(ENVIRONMENT, environment, candidate.text()))
                .reduce((first, last) -> last)
                .map(Evidence::eventId)
                .orElse(null);
        if (currentSource != null) {
            return currentSource;
        }
        if (serviceType != null && currentTurnAcceptsEvaluation(context, serviceType)) {
            String humanSource = pertinentHumanEvaluation(conversation, context, serviceType).stream()
                    .filter(message -> explicitlySupports(ENVIRONMENT, environment,
                            message.text() == null ? "" : message.text()))
                    .reduce((first, last) -> last)
                    .map(ReceptionMessage::eventId)
                    .orElse(null);
            if (humanSource != null) {
                return humanSource;
            }
        }
        throw new OrderToolException("ENVIRONMENT_NOT_CONFIRMED", "ASK_FOR_ENVIRONMENT",
                List.of("environment"),
                "Preciso confirmar qual ambiente você quer incluir no pedido.");
    }

    /**
     * Evidence always comes from the current inbound turn first. A completed
     * human return may add only the contiguous evaluation block scoped to the
     * requested service; that proposal never overrides a current restriction
     * or refusal, never authorizes unrelated services or profile facts, and
     * cannot become an acceptance without the customer's current decision.
     */
    private List<Evidence> currentEvidence(ToolExecutionContext context) {
        List<Evidence> values = new ArrayList<>();
        for (String eventId : context.sourceMessageIds()) {
            if (transcript != null) {
                Optional<ReceptionMessage> message = transcript.findByEventId(eventId);
                if (message.isPresent()
                        && message.get().senderType() != ReceptionMessageSender.CONTACT) {
                    continue;
                }
            }
            values.add(new Evidence(eventId, transcript == null ? "" : sourceText(eventId)));
        }
        return values;
    }

    private boolean currentTurnAllowsHumanService(ToolExecutionContext context, String serviceType) {
        List<Evidence> current = currentEvidence(context);
        if (current.isEmpty()) {
            return false;
        }
        String raw = String.join(" ", current.stream()
                .map(Evidence::text)
                .filter(text -> text != null && !text.isBlank())
                .toList());
        if (raw.isBlank()) {
            return false;
        }
        for (CommercialPolicyService.ServiceFixture service : policy.services()) {
            if (!service.serviceType().equalsIgnoreCase(serviceType)
                    && servicePositivelyMentioned(service.serviceType(), raw)) {
                return false;
            }
        }
        return !(serviceMentioned(serviceType, raw)
                && !servicePositivelyMentioned(serviceType, raw));
    }

    private boolean currentTurnAcceptsEvaluation(ToolExecutionContext context, String serviceType) {
        List<Evidence> current = currentEvidence(context);
        if (current.isEmpty()) {
            return false;
        }
        String raw = String.join(" ", current.stream()
                .map(Evidence::text)
                .filter(text -> text != null && !text.isBlank())
                .toList());
        if (raw.isBlank() || raw.contains("?")) {
            return false;
        }
        String normalized = normalizeEvidence(raw);
        if (restrictsOrRefuses(normalized) || !approvesEvaluation(normalized)) {
            return false;
        }
        for (CommercialPolicyService.ServiceFixture service : policy.services()) {
            if (!service.serviceType().equalsIgnoreCase(serviceType)
                    && servicePositivelyMentioned(service.serviceType(), raw)) {
                return false;
            }
        }
        return !(FacadeScope.applies(serviceType) && mentionsExplicitFacadeScope(raw));
    }

    private List<ReceptionMessage> pertinentHumanEvaluation(ReceptionConversation conversation,
                                                            ToolExecutionContext context,
                                                            String serviceType) {
        if (serviceType == null || !humanEvaluationStillCurrent(conversation, context)) {
            return List.of();
        }
        List<ReceptionMessage> human = humanEvaluationMessages(conversation);
        if (human.isEmpty()) {
            return List.of();
        }
        String combined = String.join("\n", human.stream()
                .map(message -> message.text() == null ? "" : message.text())
                .toList());
        List<String> services = serviceTypesMentioned(combined);
        return services.size() == 1 && services.getFirst().equalsIgnoreCase(serviceType)
                ? human : List.of();
    }

    private List<String> serviceTypesMentioned(String source) {
        List<String> services = new ArrayList<>();
        for (String clause : positiveClauses(source)) {
            for (CommercialPolicyService.ServiceFixture service : policy.services()) {
                if (serviceMentioned(service.serviceType(), clause)
                        && !services.contains(service.serviceType())) {
                    services.add(service.serviceType());
                }
            }
        }
        return services;
    }

    private boolean humanEvaluationStillCurrent(ReceptionConversation conversation,
                                                ToolExecutionContext context) {
        if (transcript == null || conversation.resumeStatus() != ResumeStatus.COMPLETED
                || conversation.resumeBoundarySequence() <= 0) {
            return false;
        }
        List<ReceptionMessage> messages = orderedTranscript(conversation.id());
        int boundary = Math.min(conversation.resumeBoundarySequence(), messages.size());
        Set<String> currentIds = new HashSet<>(context.sourceMessageIds());
        for (int index = boundary; index < messages.size(); index++) {
            ReceptionMessage message = messages.get(index);
            if (message.createdAt().isAfter(context.now())) {
                continue;
            }
            if (message.senderType() == ReceptionMessageSender.CONTACT
                    && message.direction() == ReceptionMessageDirection.INBOUND
                    && !currentIds.contains(message.eventId())
                    && !currentIds.contains(message.id())) {
                return false;
            }
        }
        return true;
    }

    private List<ReceptionMessage> humanEvaluationMessages(ReceptionConversation conversation) {
        if (transcript == null || conversation.resumeStatus() != ResumeStatus.COMPLETED
                || conversation.resumeBoundarySequence() <= 0) {
            return List.of();
        }
        List<ReceptionMessage> messages = orderedTranscript(conversation.id());
        int boundary = Math.min(conversation.resumeBoundarySequence(), messages.size());
        List<ReceptionMessage> human = new ArrayList<>();
        for (int index = boundary - 1; index >= 0; index--) {
            ReceptionMessage message = messages.get(index);
            if (message.senderType() != ReceptionMessageSender.HUMAN) {
                break;
            }
            human.add(message);
        }
        Collections.reverse(human);
        return human;
    }

    private List<ReceptionMessage> orderedTranscript(String conversationId) {
        return transcript.findByConversationId(conversationId).stream()
                .sorted(Comparator.comparing(ReceptionMessage::createdAt)
                        .thenComparing(ReceptionMessage::eventId))
                .toList();
    }

    private static boolean restrictsOrRefuses(String normalized) {
        return normalized.matches(".*\\b(nao|nunca|jamais|nem|sem|recuso|recusar|recusei|"
                + "desisto|desistir|dispenso|cancela|cancelar|cancelei|exceto|menos|so|apenas|"
                + "somente|mudei|mudar|troquei|trocar|outro|outra)\\b.*")
                || normalized.matches(".*\\b(?:nova|novo)\\s+(?:compra|pedido|contratacao|contrato)\\b.*")
                || normalized.matches(".*\\b(?:mais uma|de novo|novamente)\\b.*");
    }

    private static boolean approvesEvaluation(String normalized) {
        return normalized.matches(".*\\b(?:pode(?:mos)?\\s+(?:seguir|continuar|incluir|fazer|orcar|"
                + "fechar|confirmar|aprovar|usar|considerar|manter)|segue|seguir|continuar|fechado|"
                + "fechar|aprovado|aprovo|aprovar|confirmo|confirmado|concordo|autorizo|aceito|"
                + "conforme|sim|ok|okay|perfeito|certo|isso)\\b.*")
                || normalized.matches(".*\\bde acordo\\b.*")
                || normalized.matches(".*\\bavaliacao da arquiteta\\b.*")
                || normalized.matches(".*\\b(?:orcamento|proposta|avaliacao)\\b.*\\barquiteta\\b.*")
                || normalized.matches(".*\\barquiteta\\b.*\\b(?:aprovou|avaliou|indicou)\\b.*");
    }

    private static boolean mentionsExplicitFacadeScope(String source) {
        String normalized = normalizeEvidence(source).replace("decor fachada", " ");
        return Pattern.compile("(?<![\\p{L}\\p{N}])(fachada|muro|parede externa|parede)"
                + "(?![\\p{L}\\p{N}])").matcher(normalized).find();
    }

    private static int itemNumberArg(Map<String, Object> args) {
        Object value = args.get("itemNumber");
        if (value == null || value.toString().isBlank()) {
            throw OrderToolException.itemNumberRequired();
        }
        try {
            int number = value instanceof Number numberValue
                    ? numberValue.intValue() : Integer.parseInt(value.toString().trim());
            if (number < 1) {
                throw OrderToolException.itemNumberRequired();
            }
            return number;
        } catch (NumberFormatException invalid) {
            throw OrderToolException.itemNumberRequired();
        }
    }

    private Map<String, Object> handoff(String contactId, Map<String, Object> args,
                                        ToolExecutionContext context) {
        ReceptionConversation conversation = conversation(contactId);
        ReceptionConversation human = conversation.requestHumanHandoff(stringArg(args, "reason"), context.now());
        if (human != conversation) {
            human = conversations.save(human);
            persistHandoffNotification(human, context.lease().turnId(), context.now());
            persistHandoffConfirmation(human, context.now());
        }
        persistHandoffAck(human, context.lease().turnId(), context.now());
        return Map.of("status", "TRANSFERRED", "ownership", "HUMAN",
                "ackMessage", HUMAN_HANDOFF_ACK, "handoffId", handoffId(human));
    }

    private void recordIcpSkippedBeforeTerms(ReceptionConversation conversation,
                                             List<CustomerFact> currentFacts,
                                             ToolExecutionContext context) {
        if (icpObservations == null) {
            return;
        }
        List<String> missing = policy.missingIcpFields(currentFacts, context.now());
        if (missing.isEmpty()) {
            return;
        }
        String idempotencyKey = "icp-before-terms:" + conversation.id() + ":"
                + context.lease().turnId() + ":" + conversation.selectedService();
        IcpObservationEvent event = IcpObservationEvent.beforeTerms(conversation.id(),
                context.lease().turnId(), conversation.selectedService(), missing, idempotencyKey,
                context.now());
        try {
            icpObservations.appendIfAbsent(event);
        } catch (RuntimeException ignored) {
            // Observability must not turn a valid commercial continuation into
            // a customer-visible failure. The durable tool ledger still records
            // the successful terms transition.
        }
    }

    private void persistHandoffNotification(ReceptionConversation human, String turnId, Instant now) {
        if (handoffNotifications == null) {
            return;
        }
        List<CustomerFact> currentFacts = facts.findCurrentByContactId(human.contactId(), now);
        List<String> missing = policy.missingIcpFields(currentFacts, now);
        List<String> present = policy.mandatoryIcpFields().stream()
                .filter(field -> !missing.contains(field)).toList();
        HumanHandoffNotification notification = HumanHandoffNotification.create(
                handoffId(human), human.id(), turnId, human.handoffReason(), human.selectedService(),
                human.commercialStage().name(), human.paymentStatus().name(), present, missing, now);
        try {
            handoffNotifications.notifyIfAbsent(notification);
        } catch (RuntimeException ignored) {
            // The visible acknowledgement and HUMAN ownership remain safe even
            // when an optional notification sink is unavailable.
        }
    }

    private void persistHandoffConfirmation(ReceptionConversation human, Instant now) {
        if (handoffConfirmations == null || AiFundsHandoff.isQueued(human)) {
            return;
        }
        handoffConfirmations.createIfAbsent(HandoffConfirmation.pending(
                handoffAckEventId(human), handoffId(human), human.id(), human.contactId(),
                HUMAN_HANDOFF_ACK, now));
    }

    private void persistHandoffAck(ReceptionConversation human, String correlationId, Instant now) {
        if (transcript == null) {
            return;
        }
        transcript.appendIfAbsent(new ReceptionMessage(UUID.randomUUID().toString(), handoffAckEventId(human),
                correlationId, human.id(), human.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.URBA, ReceptionMessageType.TEXT, HUMAN_HANDOFF_ACK,
                null, null, now));
    }

    public static String handoffId(ReceptionConversation human) {
        return HumanHandoffIds.idempotencyKey(human.id(), human.version());
    }

    public static String handoffAckEventId(ReceptionConversation human) {
        return ReceptionEventIds.outbound("human-handoff:" + handoffId(human), human.id());
    }

    private ReceptionConversation conversation(String contactId) {
        return conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
    }

    private static FactConfidence confidence(Map<String, Object> args) {
        Object value = args.get("confidence");
        return value == null ? FactConfidence.CONFIRMED : FactConfidence.valueOf(value.toString().toUpperCase(Locale.ROOT));
    }

    private String sourceMessageIdFor(String type, String value, ToolExecutionContext context) {
        if (transcript == null) {
            return context.sourceMessageId();
        }
        return currentEvidence(context).stream()
                .filter(candidate -> explicitlySupports(type, value, candidate.text()))
                .reduce((first, last) -> last)
                .map(Evidence::eventId)
                .orElse(context.sourceMessageId());
    }

    private String sourceText(String eventId) {
        if (transcript == null) {
            return "";
        }
        return transcript.findByEventId(eventId).map(message ->
                message.text() == null ? "" : message.text()).orElse("");
    }

    private static boolean explicitlySupports(String type, String value, String source) {
        if (isNotInformedValue(value)) {
            return !ENVIRONMENT.equals(type);
        }
        if (source == null || source.isBlank()) return false;
        String normalizedSource = normalizeEvidence(source);
        String normalizedValue = normalizeEvidence(value.replace('_', ' '));
        if ("FIRST_TIME_HIRING".equals(type)) {
            if ("SIM".equals(value)) {
                return !containsNegation(normalizedSource)
                        && (normalizedSource.contains("primeira vez")
                        || normalizedSource.matches(".*\\b(sim|yes|true)\\b.*"));
            }
            if ("NÃO".equals(value)) {
                return containsNegation(normalizedSource)
                        || normalizedSource.matches(".*\\b(no|false)\\b.*");
            }
            return false;
        }
        if ("SELECTED_SERVICE".equals(type)) {
            // A correction may negate the previous service in the same
            // sentence while positively naming the replacement service.
            if (normalizedSource.contains(normalizedValue)) {
                return true;
            }
            // DECOR is retained only as an input alias for Decor Interiores.
            // The persisted value is canonical, so evidence such as
            // "Quero contratar Decor" must still support the canonical fact.
            return "DECOR_INTERIORES".equals(value)
                    && normalizedSource.matches(".*\\bdecor\\b.*");
        }
        if (containsNegation(normalizedSource)) {
            return false;
        }
        return switch (type) {
            case "PRONOUN_PREFERENCE" -> normalizedSource.contains(normalizedValue);
            case "OCCUPATION", "NEED" -> normalizedSource.contains(normalizedValue);
            case ENVIRONMENT -> containsWholePhrase(normalizedSource, normalizedValue);
            case "SELECTED_SERVICE" -> normalizedSource.contains(normalizedValue);
            default -> false;
        };
    }

    private static boolean containsWholePhrase(String normalizedSource, String normalizedValue) {
        if (normalizedValue == null || normalizedValue.isBlank()) {
            return false;
        }
        String sourceWords = normalizedSource.replaceAll("[^\\p{L}\\p{N}]+", " ").trim()
                .replaceAll("\\s+", " ");
        String valueWords = normalizedValue.replaceAll("[^\\p{L}\\p{N}]+", " ").trim()
                .replaceAll("\\s+", " ");
        if (valueWords.isBlank()) {
            return false;
        }
        Pattern phrase = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(valueWords)
                + "(?![\\p{L}\\p{N}])");
        return phrase.matcher(sourceWords).find();
    }

    private static boolean containsNegation(String normalizedSource) {
        return normalizedSource.matches(".*\\b(nao|nunca|jamais|nem|sem|recuso|recusei|"
                + "desisto|dispenso)\\b.*");
    }

    private static String normalizeEvidence(String value) {
        String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return decomposed.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private String canonicalFactValue(String type, String value) {
        return switch (type) {
            case "PRONOUN_PREFERENCE", "OCCUPATION" -> canonicalFreeText(value);
            case "FIRST_TIME_HIRING" -> canonicalFirstTimeHiring(value);
            case "SELECTED_SERVICE" -> canonicalService(value);
            case "NEED" -> value.trim();
            case ENVIRONMENT -> isNotInformedValue(value) ? NOT_INFORMED : value.trim();
            default -> value.trim();
        };
    }

    private static String canonicalFreeText(String value) {
        String trimmed = value.trim();
        return isNotInformedValue(trimmed) ? NOT_INFORMED : trimmed;
    }

    private static String canonicalFirstTimeHiring(String value) {
        String normalized = normalizeToken(value);
        if (isNotInformedValue(value)) {
            return NOT_INFORMED;
        }
        if (normalized.contains("NAO") || normalized.contains("NUNCA") || normalized.contains("JAMAIS")) {
            return "NÃO";
        }
        if (normalized.contains("PRIMEIRA_VEZ")) {
            return "SIM";
        }
        return switch (normalized) {
            case "YES", "SIM", "TRUE", "1" -> "SIM";
            case "NO", "NAO", "NÃO", "FALSE", "0" -> "NÃO";
            default -> throw new IllegalArgumentException("first-time hiring value is not supported: " + value);
        };
    }

    private static boolean isNotInformedValue(String value) {
        String token = normalizeToken(value);
        boolean sentinel = switch (token) {
            case "NAO_INFORMADO", "PREFIRO_NAO_RESPONDER", "PREFIRO_NAO_INFORMAR",
                    "PREFER_NOT_TO_ANSWER", "NAO_QUERO_INFORMAR", "NAO_QUERO_RESPONDER",
                    "SEM_INFORMACAO" -> true;
            default -> false;
        };
        if (sentinel) {
            return true;
        }
        if (PROFILE_SKIP_PATTERN.matcher(token).matches()
                || PROFILE_REFUSAL_PATTERN.matcher(token).matches()) {
            return true;
        }
        return token.endsWith("SEM_RESPONDER") || token.endsWith("SEM_INFORMAR");
    }

    private static String normalizeEnvironment(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private String canonicalService(String value) {
        String normalized = normalizeToken(value);
        if ("DECOR".equals(normalized)) {
            return "DECOR_INTERIORES";
        }
        return policy.services().stream()
                .filter(service -> normalizeToken(service.serviceType()).equals(normalized)
                        || normalizeToken(service.name()).equals(normalized))
                .map(CommercialPolicyService.ServiceFixture::serviceType)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "selected service is not present in the approved catalog: " + value));
    }

    private static String normalizeToken(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", " ")
                .trim()
                .replaceAll("\\s+", "_");
    }

    private static String contractingUnitId(String conversationId, String sourceMessageId, String label) {
        try {
            String canonicalLabel = normalizeEvidence(label);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    (conversationId + ":" + sourceMessageId + ":" + canonicalLabel).getBytes(StandardCharsets.UTF_8));
            return "unit_" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String stringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value.toString().trim();
    }

    private static String optionalStringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null || value.toString().isBlank() ? null : value.toString().trim();
    }

    /**
     * Keep the persisted fact vocabulary canonical while tolerating a small,
     * explicit set of labels that language models commonly emit when they
     * paraphrase the business field name.
     */
    private static String canonicalFactType(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", " ")
                .trim();
        return switch (normalized) {
            case "PRONOUN PREFERENCE", "PRONOUNS", "PRONOME", "PRONOMES",
                    "PREFERRED PRONOUN", "PREFERRED PRONOUNS" -> "PRONOUN_PREFERENCE";
            case "FIRST TIME HIRING", "FIRST TIME", "HIRING EXPERIENCE",
                    "EXPERIENCE WITH DESIGN HIRING", "EXPERIENCIA COM CONTRATACAO DE DESIGN" ->
                    "FIRST_TIME_HIRING";
            case "OCCUPATION", "PROFESSION", "PROFISSAO" -> "OCCUPATION";
            case "SELECTED SERVICE", "SERVICE", "SERVICO", "SELECTED SERVICO" ->
                    "SELECTED_SERVICE";
            case "NEED", "NECESSIDADE", "PROJECT NEED" -> "NEED";
            case ENVIRONMENT, "AMBIENTE" -> ENVIRONMENT;
            default -> normalized.replace(' ', '_');
        };
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
    }
}
