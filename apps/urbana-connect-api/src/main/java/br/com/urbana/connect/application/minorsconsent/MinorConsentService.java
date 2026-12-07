package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.application.security.PrivateLinkCode;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.model.Cpf;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentStatus;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.springframework.dao.DuplicateKeyException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Application boundary for the private minors consent. The raw locator token is
 * returned once and only its SHA-256 hash is durable. Acceptance data is stored
 * apart from the general terms and never enters the conversation transcript.
 */
public class MinorConsentService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ReceptionConversationGateway conversations;
    private final ContractingOrderGateway orders;
    private final MinorConsentRequestGateway requests;
    private final MinorConsentAcceptanceGateway acceptances;
    private final BriefingRetentionGateway retentions;
    private final MinorConsentTermsCatalog terms;
    private final MinorConsentProperties properties;
    private final Clock clock;
    private final String codeSecret;
    private ExclusiveOperation operations = ExclusiveOperation.unguarded();

    public void setOperations(ExclusiveOperation operations) {
        this.operations = operations;
    }

    public MinorConsentService(ReceptionConversationGateway conversations,
                               ContractingOrderGateway orders,
                               MinorConsentRequestGateway requests,
                               MinorConsentAcceptanceGateway acceptances,
                               BriefingRetentionGateway retentions,
                               MinorConsentTermsCatalog terms,
                               MinorConsentProperties properties,
                               Clock clock, String codeSecret) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.orders = Objects.requireNonNull(orders, "orders");
        this.requests = Objects.requireNonNull(requests, "requests");
        this.acceptances = Objects.requireNonNull(acceptances, "acceptances");
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.terms = Objects.requireNonNull(terms, "terms");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.codeSecret = codeSecret == null ? "" : codeSecret.trim();
        Duration ttl = properties.getTokenTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalStateException("urbana.minors-consent.token-ttl must be positive");
        }
    }

    /** Opens or reissues the single private request for this unit and order revision. */
    public OpenResult open(String contactId, String conversationId, long orderRevision) {
        require(contactId, "contactId");
        require(conversationId, "conversationId");
        if (orderRevision < 0) {
            throw MinorConsentException.invalid("orderRevision must be non-negative");
        }
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .filter(found -> conversationId.equals(found.id()))
                .orElseThrow(MinorConsentException::notFound);
        ConsentUnit unit = orders.findByConversationId(conversationId)
                .map(order -> orderUnit(conversation, order, orderRevision))
                .orElseGet(() -> conversationUnit(conversation));
        return operations.run(ExclusiveOperation.minorConsentKey(unit.id()),
                () -> openForUnit(conversation, unit, orderRevision));
    }

    private OpenResult openForUnit(ReceptionConversation conversation, ConsentUnit unit, long orderRevision) {
        ensureNotPurged(unit.id());

        Instant now = clock.instant();
        MinorConsentTerms current = terms.current();
        String rawToken = newToken();
        String tokenHash = MinorConsentTerms.sha256(rawToken);
        Instant expiresAt = now.plus(properties.getTokenTtl());

        Optional<MinorConsentRequest> existing = requests
                .findByContractingUnitIdAndOrderRevision(unit.id(), orderRevision);
        MinorConsentRequest request;
        if (existing.isPresent()) {
            request = reissue(existing.orElseThrow(), tokenHash, current, now, expiresAt);
        } else {
            MinorConsentRequest created = MinorConsentRequest.open(UUID.randomUUID().toString(),
                    tokenHash, conversation.id(), conversation.contactId(), unit.id(), unit.serviceType(),
                    unit.environmentLabel(), orderRevision, current, now, expiresAt);
            try {
                request = requests.create(created);
            } catch (DuplicateKeyException race) {
                MinorConsentRequest raced = requests
                        .findByContractingUnitIdAndOrderRevision(unit.id(), orderRevision)
                        .orElseThrow(() -> race);
                request = reissue(raced, tokenHash, current, now, expiresAt);
            }
        }
        return new OpenResult(request, rawToken, properties.pagePath(rawToken),
                properties.pageUrl(rawToken), PrivateLinkCode.issue(codeSecret, rawToken));
    }

    public PageView view(String token) {
        MinorConsentRequest request = requireRequest(token);
        ensureNotPurged(request.contractingUnitId());
        MinorConsentStatus status = request.effectiveStatus(clock.instant());
        if (status == MinorConsentStatus.ACCEPTED) {
            MinorConsentAcceptance acceptance = acceptances.findByRequestId(request.id())
                    .orElseThrow(MinorConsentException::unavailable);
            return new PageView(request, acceptance, status);
        }
        if (status != MinorConsentStatus.PENDING) {
            throw MinorConsentException.unavailable();
        }
        requireCurrentOrder(request);
        if (!terms.current().hash().equals(request.terms().hash())) {
            throw MinorConsentException.unavailable();
        }
        return new PageView(request, null, status);
    }

    /**
     * Records the separate acceptance under the unit's exclusive lock, so the
     * evidence cannot land after the private consent records were removed. A
     * repeated submission for the same link returns the existing evidence; a
     * different revision or an outdated term fails closed.
     */
    public MinorConsentAcceptance accept(String token, AcceptanceCommand command) {
        Objects.requireNonNull(command, "command");
        if (!PrivateLinkCode.verify(codeSecret, token, command.verificationCode())) {
            throw MinorConsentException.invalid("código de confirmação inválido");
        }
        if (!command.declarationAccepted()) {
            throw MinorConsentException.invalid("a declaração de ciência e concordância é obrigatória");
        }
        String unitId = requireRequest(token).contractingUnitId();
        return operations.run(ExclusiveOperation.minorConsentKey(unitId), () -> acceptLocked(token, command));
    }

    private MinorConsentAcceptance acceptLocked(String token, AcceptanceCommand command) {
        MinorConsentRequest request = requireRequest(token);
        ensureNotPurged(request.contractingUnitId());
        Instant now = clock.instant();
        MinorConsentStatus status = request.effectiveStatus(now);
        if (status == MinorConsentStatus.ACCEPTED) {
            MinorConsentAcceptance existing = acceptances.findByRequestId(request.id())
                    .orElseThrow(MinorConsentException::unavailable);
            if (existing.requestRevision() != request.requestRevision()) {
                throw MinorConsentException.conflict();
            }
            return existing;
        }
        if (status != MinorConsentStatus.PENDING) {
            throw MinorConsentException.unavailable();
        }
        requireCurrentOrder(request);
        if (!request.terms().version().equals(command.termsVersion())
                || !request.terms().hash().equals(command.termsHash())) {
            throw MinorConsentException.termsStale();
        }
        if (!terms.current().hash().equals(request.terms().hash())) {
            throw MinorConsentException.termsStale();
        }

        Cpf cpf;
        try {
            cpf = Cpf.parse(command.guardianCpf());
        } catch (IllegalArgumentException failure) {
            throw MinorConsentException.invalid(failure.getMessage());
        }
        MinorConsentAcceptance acceptance;
        try {
            acceptance = MinorConsentAcceptance.record(request, UUID.randomUUID().toString(),
                    command.guardianName(), cpf, command.guardianAddress(), command.guardianContact(),
                    command.guardianEmail(), command.childName(), command.childBirthDate(),
                    LocalDate.now(clock), now);
        } catch (MinorConsentException failure) {
            throw failure;
        } catch (IllegalArgumentException failure) {
            throw MinorConsentException.invalid(failure.getMessage());
        }

        MinorConsentAcceptance saved;
        try {
            saved = acceptances.create(acceptance);
        } catch (DuplicateKeyException race) {
            MinorConsentAcceptance existing = acceptances.findByRequestId(request.id())
                    .orElseThrow(MinorConsentException::conflict);
            return recoverExisting(request, existing, now);
        }
        MinorConsentRequest accepted = request.accept(saved.id(), now);
        Optional<MinorConsentRequest> updated = requests.update(accepted, request.version());
        if (updated.isEmpty()) {
            MinorConsentRequest current = requests.findByTokenHash(request.tokenHash())
                    .orElseThrow(MinorConsentException::conflict);
            if (current.status() == MinorConsentStatus.ACCEPTED) {
                return acceptances.findByRequestId(current.id())
                        .orElseThrow(MinorConsentException::conflict);
            }
            throw MinorConsentException.conflict();
        }
        return saved;
    }

    /**
     * A previous attempt may have inserted the immutable acceptance and failed
     * before marking the request. Completing that mark keeps both documents
     * consistent without replacing the original CPF or guardian data.
     */
    private MinorConsentAcceptance recoverExisting(MinorConsentRequest request,
                                                   MinorConsentAcceptance existing, Instant now) {
        if (existing.requestRevision() != request.requestRevision()) {
            throw MinorConsentException.conflict();
        }
        if (request.status() != MinorConsentStatus.ACCEPTED) {
            requests.update(request.accept(existing.id(), now), request.version());
        }
        return existing;
    }

    private MinorConsentRequest reissue(MinorConsentRequest request, String tokenHash,
                                        MinorConsentTerms current, Instant now, Instant expiresAt) {
        if (request.status() == MinorConsentStatus.ACCEPTED) {
            throw MinorConsentException.alreadyAccepted();
        }
        MinorConsentRequest rotated = request.reissue(tokenHash, current, now, expiresAt);
        return requests.update(rotated, request.version())
                .orElseThrow(MinorConsentException::conflict);
    }

    private MinorConsentRequest requireRequest(String token) {
        if (token == null || token.isBlank() || token.length() > 256) {
            throw MinorConsentException.notFound();
        }
        return requests.findByTokenHash(MinorConsentTerms.sha256(token))
                .orElseThrow(MinorConsentException::notFound);
    }

    private void ensureNotPurged(String contractingUnitId) {
        if (retentions.findByContractingUnitId(contractingUnitId)
                .map(retention -> retention.blocksContentAccess())
                .orElse(false)) {
            throw MinorConsentException.unavailable();
        }
    }

    private void requireCurrentOrder(MinorConsentRequest request) {
        orders.findByConversationId(request.conversationId()).ifPresent(order -> {
            if (order.revision() != request.orderRevision()
                    || order.items().stream().noneMatch(item -> item.contractingUnitId().equals(request.contractingUnitId()))) {
                throw MinorConsentException.staleRevision();
            }
        });
    }

    private static ConsentUnit orderUnit(ReceptionConversation conversation, ContractingOrder order,
                                         long orderRevision) {
        if (order.revision() != orderRevision) {
            throw MinorConsentException.staleRevision();
        }
        ContractingOrderItem item = order.items().size() == 1
                ? order.items().getFirst()
                : order.items().stream()
                        .filter(candidate -> candidate.contractingUnitId().equals(conversation.contractingUnitId()))
                        .findFirst()
                        .orElseThrow(() -> MinorConsentException.invalid(
                                "identifique o ambiente do pedido antes de abrir o consentimento"));
        return new ConsentUnit(item.contractingUnitId(), item.serviceType(), item.environmentLabel());
    }

    private static ConsentUnit conversationUnit(ReceptionConversation conversation) {
        if (conversation.contractingUnitId() == null || conversation.contractingUnitId().isBlank()
                || conversation.selectedService() == null || conversation.selectedService().isBlank()
                || conversation.environmentLabel() == null || conversation.environmentLabel().isBlank()) {
            throw MinorConsentException.invalid(
                    "a conversa precisa de unidade, serviço e ambiente antes do consentimento");
        }
        return new ConsentUnit(conversation.contractingUnitId(), conversation.selectedService(),
                conversation.environmentLabel());
    }

    private record ConsentUnit(String id, String serviceType, String environmentLabel) { }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw MinorConsentException.invalid(field + " must not be blank");
        }
    }

    public record OpenResult(MinorConsentRequest request, String token, String pagePath, String pageUrl,
                             String verificationCode) {
    }

    public record PageView(MinorConsentRequest request, MinorConsentAcceptance acceptance,
                           MinorConsentStatus status) {
    }

    public record AcceptanceCommand(String verificationCode, String guardianName, String guardianCpf,
                                    String guardianAddress, String guardianContact, String guardianEmail,
                                    String childName, LocalDate childBirthDate, boolean declarationAccepted,
                                    String termsVersion, String termsHash) {
    }
}
