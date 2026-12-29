package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeItemStatus;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reissues the protected briefing locator for a verified customer message.
 * The locator is only a locator: the page still requires the browser-bound
 * WhatsApp challenge. The raw link is returned to the channel boundary and is
 * never written to the transcript, tool ledger, logs or model context.
 */
public final class BriefingLinkDeliveryService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TOKEN_BYTES = 32;

    private final ReceptionConversationGateway conversations;
    private final PaymentChargeGateway charges;
    private final JointChargeGateway jointCharges;
    private final PaymentProperties properties;
    private ContractingOrderGateway orders;
    private BriefingLocatorVault locators;
    private BriefingRetentionGateway retentions;

    public BriefingLinkDeliveryService(ReceptionConversationGateway conversations,
                                       PaymentChargeGateway charges,
                                       JointChargeGateway jointCharges,
                                       PaymentProperties properties) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.jointCharges = Objects.requireNonNull(jointCharges, "jointCharges");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /** Optional order history resolves customer-facing environment labels. */
    public void setContractingOrders(ContractingOrderGateway orders) {
        this.orders = orders;
    }

    /** When notices own the encrypted locator, keep that copy in sync. */
    public void setBriefingLocatorVault(BriefingLocatorVault locators) {
        this.locators = locators;
    }

    /** Authoritative unit disposition guard; absent means fail closed. */
    public void setBriefingRetentionGateway(BriefingRetentionGateway retentions) {
        this.retentions = retentions;
    }

    /**
     * Reissue without conversational context (automatic simulator delivery).
     * Ambiguity among multiple released briefings is refused instead of guessed.
     */
    public Optional<String> reissueCurrentLink(String contactId, Instant now) {
        return reissueRequestedLink(contactId, null, now).linkOptional();
    }

    /** Explicit request variant; only an unambiguous released unit yields a link. */
    public Optional<String> reissueCurrentLink(String contactId, String requestText, Instant now) {
        return reissueRequestedLink(contactId, requestText, now).linkOptional();
    }

    /**
     * Resolve a customer reissue request against the units of this conversation.
     * An explicit environment/service is honored even when its charge is not
     * released, so a pending or reviewed purchase never falls back to another
     * unit. Without an explicit unit, the current released unit is preferred;
     * otherwise a single eligible released briefing is recovered, while two or
     * more eligible briefings require clarification.
     */
    public ReissueResult reissueRequestedLink(String contactId, String requestText, Instant now) {
        Objects.requireNonNull(contactId, "contactId");
        Objects.requireNonNull(now, "now");
        String base = baseUrl();
        if (base.isEmpty()) {
            return ReissueResult.noBriefing();
        }
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElse(null);
        if (conversation == null || conversation.contractingUnitId() == null) {
            return ReissueResult.noBriefing();
        }
        List<UnitBriefing> catalog = catalog(conversation);
        List<UnitBriefing> matches = matchingUnits(catalog, requestText);
        if (!matches.isEmpty()) {
            return resolveMatched(conversation, matches, base, now);
        }
        return resolveUnspecified(conversation, catalog, base, now);
    }

    private ReissueResult resolveMatched(ReceptionConversation conversation,
                                         List<UnitBriefing> matches,
                                         String base, Instant now) {
        if (matches.size() > 1) {
            List<String> releasedOptions = matches.stream()
                    .filter(unit -> unit.state() == UnitState.RELEASED)
                    .map(BriefingLinkDeliveryService::labelOf)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            List<String> pending = matches.stream()
                    .filter(unit -> unit.state() == UnitState.PAYMENT_PENDING)
                    .map(BriefingLinkDeliveryService::labelOf)
                    .filter(Objects::nonNull)
                    .filter(label -> !releasedOptions.contains(label))
                    .distinct()
                    .toList();
            if (releasedOptions.isEmpty() && pending.isEmpty()) {
                List<String> labels = matches.stream()
                        .map(BriefingLinkDeliveryService::labelOf)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
                return ReissueResult.clarification(labels, List.of());
            }
            return ReissueResult.clarification(releasedOptions, pending);
        }
        return resolveUnit(conversation, matches.getFirst(), base, now);
    }

    private ReissueResult resolveUnit(ReceptionConversation conversation, UnitBriefing unit,
                                      String base, Instant now) {
        return switch (unit.state()) {
            case RELEASED -> reissueSpecific(conversation, unit, base, now);
            case PAYMENT_PENDING -> ReissueResult.status(
                    ReissueResult.Outcome.PAYMENT_PENDING, unit);
            case PAYMENT_UNDER_REVIEW -> ReissueResult.status(
                    ReissueResult.Outcome.PAYMENT_UNDER_REVIEW, unit);
            case NOT_RELEASED -> ReissueResult.status(
                    ReissueResult.Outcome.NOT_RELEASED, unit);
        };
    }

    private ReissueResult resolveUnspecified(ReceptionConversation conversation,
                                             List<UnitBriefing> catalog,
                                             String base, Instant now) {
        UnitBriefing current = catalog.stream()
                .filter(unit -> unit.unitId().equals(conversation.contractingUnitId()))
                .findFirst()
                .orElse(null);
        if (current != null && current.state() == UnitState.RELEASED) {
            return reissueSpecific(conversation, current, base, now);
        }
        String currentUnitId = current == null ? null : current.unitId();
        List<UnitBriefing> released = catalog.stream()
                .filter(unit -> unit.state() == UnitState.RELEASED)
                .filter(unit -> !unit.unitId().equals(currentUnitId))
                .toList();
        if (released.isEmpty()) {
            return current == null
                    ? ReissueResult.noBriefing()
                    : resolveUnit(conversation, current, base, now);
        }
        if (released.size() == 1) {
            return reissueSpecific(conversation, released.getFirst(), base, now);
        }
        // Only units that can actually be safely reissued compete for the choice.
        List<UnitBriefing> eligible = new ArrayList<>();
        for (UnitBriefing unit : released) {
            if (!contentBlocked(unit.unitId())) {
                eligible.add(unit);
            }
        }
        if (eligible.isEmpty()) {
            return ReissueResult.unavailable(null);
        }
        if (eligible.size() == 1) {
            return reissueSpecific(conversation, eligible.getFirst(), base, now);
        }
        List<String> options = eligible.stream()
                .map(BriefingLinkDeliveryService::labelOf)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<String> pending = catalog.stream()
                .filter(unit -> unit.state() == UnitState.PAYMENT_PENDING)
                .map(BriefingLinkDeliveryService::labelOf)
                .filter(Objects::nonNull)
                .filter(label -> !options.contains(label))
                .distinct()
                .toList();
        return ReissueResult.clarification(options, pending);
    }

    private ReissueResult reissueSpecific(ReceptionConversation conversation, UnitBriefing unit,
                                          String base, Instant now) {
        Optional<String> link = reissueUnit(conversation, unit.unitId(), base, now);
        return link.map(value -> ReissueResult.reissued(value, unit))
                .orElseGet(() -> ReissueResult.unavailable(unit));
    }

    private List<UnitBriefing> catalog(ReceptionConversation conversation) {
        Map<String, MutableUnit> units = new LinkedHashMap<>();
        if (orders != null) {
            for (ContractingOrder order : orders.findAllByConversationId(conversation.id())) {
                for (ContractingOrderItem item : order.items()) {
                    MutableUnit unit = units.computeIfAbsent(item.contractingUnitId(), MutableUnit::new);
                    if (unit.environmentLabel == null) {
                        unit.environmentLabel = item.environmentLabel();
                    }
                    if (unit.serviceName == null) {
                        unit.serviceName = item.serviceName();
                    }
                }
            }
        }
        if (conversation.contractingUnitId() != null) {
            MutableUnit current = units.computeIfAbsent(conversation.contractingUnitId(), MutableUnit::new);
            if (current.environmentLabel == null) {
                current.environmentLabel = conversation.environmentLabel();
            }
            if (current.serviceName == null) {
                current.serviceName = humanizeService(conversation.selectedService());
            }
        }

        Map<String, List<PaymentCharge>> singlesByUnit = new LinkedHashMap<>();
        for (PaymentCharge charge : charges.findByConversationId(conversation.id())) {
            singlesByUnit.computeIfAbsent(charge.contractingUnitId(), ignored -> new ArrayList<>())
                    .add(charge);
            MutableUnit unit = units.computeIfAbsent(charge.contractingUnitId(), MutableUnit::new);
            fillLabelFromOrder(unit, conversation);
            if (unit.serviceName == null) {
                unit.serviceName = humanizeService(charge.serviceType());
            }
        }
        for (Map.Entry<String, List<PaymentCharge>> entry : singlesByUnit.entrySet()) {
            PaymentCharge representative = representativeSingle(entry.getValue());
            units.get(entry.getKey()).apply(stateOf(representative.status()),
                    representative.releasedAt());
        }

        Map<String, List<JointReference>> jointsByUnit = new LinkedHashMap<>();
        for (JointCharge charge : jointCharges.findByContactId(conversation.contactId())) {
            if (!charge.conversationId().equals(conversation.id())) {
                continue;
            }
            for (JointChargeItem item : charge.items()) {
                jointsByUnit.computeIfAbsent(item.contractingUnitId(), ignored -> new ArrayList<>())
                        .add(new JointReference(charge, item));
                MutableUnit unit = units.computeIfAbsent(item.contractingUnitId(), MutableUnit::new);
                if (unit.environmentLabel == null) {
                    unit.environmentLabel = item.environmentLabel();
                }
                if (unit.serviceName == null) {
                    unit.serviceName = item.serviceName();
                }
            }
        }
        for (Map.Entry<String, List<JointReference>> entry : jointsByUnit.entrySet()) {
            JointReference representative = representativeJoint(entry.getValue());
            units.get(entry.getKey()).apply(
                    stateOf(representative.charge(), representative.item()),
                    representative.releasedAt());
        }
        return units.values().stream().map(MutableUnit::toBriefing).toList();
    }

    private void fillLabelFromOrder(MutableUnit unit, ReceptionConversation conversation) {
        if (unit.environmentLabel != null && !unit.environmentLabel.isBlank()) {
            return;
        }
        if (orders != null) {
            orders.findByContractingUnitId(unit.unitId).ifPresent(order -> order.items().stream()
                    .filter(item -> item.contractingUnitId().equals(unit.unitId))
                    .findFirst()
                    .ifPresent(item -> {
                        unit.environmentLabel = item.environmentLabel();
                        if (unit.serviceName == null) {
                            unit.serviceName = item.serviceName();
                        }
                    }));
        }
        if (unit.environmentLabel == null && unit.unitId.equals(conversation.contractingUnitId())) {
            unit.environmentLabel = conversation.environmentLabel();
        }
    }

    private static PaymentCharge representativeSingle(List<PaymentCharge> charges) {
        Optional<PaymentCharge> released = charges.stream()
                .filter(PaymentCharge::released)
                .max(Comparator.comparing(charge -> charge.releasedAt() == null
                        ? charge.createdAt() : charge.releasedAt()));
        if (released.isPresent()) {
            return released.orElseThrow();
        }
        List<PaymentCharge> current = charges.stream().filter(PaymentCharge::current).toList();
        List<PaymentCharge> pool = current.isEmpty() ? charges : current;
        return pool.stream()
                .max(Comparator.comparing(PaymentCharge::updatedAt)
                        .thenComparing(PaymentCharge::createdAt))
                .orElseThrow();
    }

    private static JointReference representativeJoint(List<JointReference> references) {
        Optional<JointReference> released = references.stream()
                .filter(reference -> reference.item().released())
                .max(Comparator.comparing(JointReference::releasedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())));
        if (released.isPresent()) {
            return released.orElseThrow();
        }
        List<JointReference> current = references.stream()
                .filter(reference -> reference.charge().current()).toList();
        List<JointReference> pool = current.isEmpty() ? references : current;
        return pool.stream()
                .max(Comparator.comparing(reference -> reference.charge().createdAt()))
                .orElseThrow();
    }

    private static UnitState stateOf(PaymentChargeStatus status) {
        return switch (status) {
            case RELEASED -> UnitState.RELEASED;
            case PENDING_CREATION, AWAITING_PAYMENT -> UnitState.PAYMENT_PENDING;
            case PAID_REVIEW_REQUIRED, PAID_ON_SUPERSEDED -> UnitState.PAYMENT_UNDER_REVIEW;
            case CREATION_FAILED, SUPERSEDED -> UnitState.NOT_RELEASED;
        };
    }

    private static UnitState stateOf(JointCharge charge, JointChargeItem item) {
        if (item.released()) {
            return UnitState.RELEASED;
        }
        if (charge.status() == JointChargeStatus.REVIEW_REQUIRED
                || charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
            return UnitState.PAYMENT_UNDER_REVIEW;
        }
        if (charge.status() == JointChargeStatus.CREATION_FAILED
                || charge.status() == JointChargeStatus.SUPERSEDED
                || item.status() == JointChargeItemStatus.SUPERSEDED) {
            return UnitState.NOT_RELEASED;
        }
        if (charge.status() == JointChargeStatus.PENDING_CREATION
                || charge.status() == JointChargeStatus.AWAITING_PAYMENT) {
            return UnitState.PAYMENT_PENDING;
        }
        if (item.status() == JointChargeItemStatus.REVIEW_REQUIRED) {
            return UnitState.PAYMENT_UNDER_REVIEW;
        }
        return UnitState.NOT_RELEASED;
    }

    private static List<UnitBriefing> matchingUnits(List<UnitBriefing> catalog, String requestText) {
        String text = normalize(requestText);
        if (text.isEmpty()) {
            return List.of();
        }
        List<UnitBriefing> byEnvironment = catalog.stream()
                .filter(unit -> containsPhrase(text, normalize(unit.environmentLabel())))
                .toList();
        if (!byEnvironment.isEmpty()) {
            return byEnvironment;
        }
        return catalog.stream()
                .filter(unit -> containsPhrase(text, normalize(unit.serviceName())))
                .toList();
    }

    private static boolean containsPhrase(String text, String phrase) {
        if (text.isEmpty() || phrase.isEmpty()) {
            return false;
        }
        return Pattern.compile("(?<![a-z0-9])" + Pattern.quote(phrase) + "(?![a-z0-9])")
                .matcher(text).find();
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }

    private static String labelOf(UnitBriefing unit) {
        if (unit.environmentLabel() != null && !unit.environmentLabel().isBlank()) {
            return unit.environmentLabel();
        }
        if (unit.serviceName() != null && !unit.serviceName().isBlank()) {
            return unit.serviceName();
        }
        return null;
    }

    private static String humanizeService(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] parts = value.replace('_', ' ').trim().split("\\s+");
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append(' ');
            }
            result.append(Character.toUpperCase(part.charAt(0)))
                    .append(part.substring(1).toLowerCase(Locale.ROOT));
        }
        return result.toString();
    }

    private enum UnitState {
        RELEASED,
        PAYMENT_PENDING,
        PAYMENT_UNDER_REVIEW,
        NOT_RELEASED
    }

    private record UnitBriefing(String unitId, String environmentLabel, String serviceName,
                                UnitState state, Instant releasedAt) { }

    private record JointReference(JointCharge charge, JointChargeItem item) {
        Instant releasedAt() {
            return item.releasedAt() != null ? item.releasedAt() : charge.releasedAt();
        }
    }

    private static final class MutableUnit {
        private final String unitId;
        private String environmentLabel;
        private String serviceName;
        private UnitState state = UnitState.NOT_RELEASED;
        private Instant releasedAt;

        private MutableUnit(String unitId) {
            this.unitId = unitId;
        }

        private void apply(UnitState next, Instant at) {
            if (state == UnitState.RELEASED && next != UnitState.RELEASED) {
                return;
            }
            state = next;
            if (next == UnitState.RELEASED && at != null
                    && (releasedAt == null || at.isAfter(releasedAt))) {
                releasedAt = at;
            } else if (next != UnitState.RELEASED) {
                releasedAt = at;
            }
        }

        private UnitBriefing toBriefing() {
            return new UnitBriefing(unitId, environmentLabel, serviceName, state, releasedAt);
        }
    }

    public record ReissueResult(Outcome outcome, String link, String unitId,
                                String environmentLabel, List<String> options,
                                List<String> pendingOptions) {
        public ReissueResult {
            Objects.requireNonNull(outcome, "outcome");
            options = options == null ? List.of() : List.copyOf(options);
            pendingOptions = pendingOptions == null ? List.of() : List.copyOf(pendingOptions);
        }

        public enum Outcome {
            REISSUED,
            CLARIFICATION_REQUIRED,
            PAYMENT_PENDING,
            PAYMENT_UNDER_REVIEW,
            NOT_RELEASED,
            UNAVAILABLE,
            NO_BRIEFING
        }

        public Optional<String> linkOptional() {
            return outcome == Outcome.REISSUED && link != null && !link.isBlank()
                    ? Optional.of(link) : Optional.empty();
        }

        private static ReissueResult reissued(String link, UnitBriefing unit) {
            return new ReissueResult(Outcome.REISSUED, link, unit.unitId(),
                    labelOf(unit), List.of(), List.of());
        }

        private static ReissueResult status(Outcome outcome, UnitBriefing unit) {
            return new ReissueResult(outcome, null, unit.unitId(), labelOf(unit),
                    List.of(), List.of());
        }

        private static ReissueResult unavailable(UnitBriefing unit) {
            return new ReissueResult(Outcome.UNAVAILABLE, null,
                    unit == null ? null : unit.unitId(),
                    unit == null ? null : labelOf(unit), List.of(), List.of());
        }

        private static ReissueResult clarification(List<String> options, List<String> pendingOptions) {
            return new ReissueResult(Outcome.CLARIFICATION_REQUIRED, null, null, null,
                    options, pendingOptions);
        }

        private static ReissueResult noBriefing() {
            return new ReissueResult(Outcome.NO_BRIEFING, null, null, null,
                    List.of(), List.of());
        }
    }

    private Optional<String> reissueUnit(ReceptionConversation conversation, String unitId,
                                         String base, Instant now) {
        if (contentBlocked(unitId)) {
            return Optional.empty();
        }
        Optional<PaymentCharge> single = charges.findCurrentByContractingUnitId(unitId);
        if (single.isPresent()) {
            PaymentCharge charge = single.orElseThrow();
            if (!charge.released()) {
                return Optional.empty();
            }
            Optional<String> existing = existingLocator(charge.id(), unitId);
            if (existing.isPresent()) {
                if (contentBlocked(unitId)) {
                    eraseLocator(charge.id(), unitId);
                    return Optional.empty();
                }
                return existing;
            }
            String rawToken = newToken();
            PaymentCharge rotated = charges.save(charge.rotateBriefingToken(sha256(rawToken), now));
            String link = base + "/briefing/" + rawToken;
            rememberLocator(charge.id(), unitId, link, now);
            if (contentBlocked(unitId)) {
                restoreSingleHash(rotated, charge.briefingTokenHash(), now);
                eraseLocator(charge.id(), unitId);
                return Optional.empty();
            }
            return Optional.of(link);
        }
        Optional<JointCharge> joint = jointCharges.findCurrentByContactId(conversation.contactId())
                .filter(charge -> charge.itemByContractingUnitId(unitId).isPresent())
                .or(() -> jointCharges.findByContactId(conversation.contactId()).stream()
                        .filter(charge -> charge.itemByContractingUnitId(unitId).isPresent())
                        .findFirst());
        return joint.flatMap(charge -> reissueJointItem(charge, unitId, base, now));
    }

    public Optional<String> reissueReleasedJointLink(ReceptionConversation conversation, String chargeId,
                                                      String unitId, Instant now) {
        String base = baseUrl();
        if (base.isEmpty() || contentBlocked(unitId)) {
            return Optional.empty();
        }
        return jointCharges.findById(chargeId)
                .filter(charge -> charge.current() && charge.released()
                        && charge.contactId().equals(conversation.contactId())
                        && charge.conversationId().equals(conversation.id()))
                .flatMap(charge -> reissueJointItem(charge, unitId, base, now));
    }

    private Optional<String> reissueJointItem(JointCharge charge, String unitId, String base, Instant now) {
        Optional<JointChargeItem> item = charge.itemByContractingUnitId(unitId);
        if (item.isEmpty() || !item.orElseThrow().released()) {
            return Optional.empty();
        }
        Optional<String> existing = existingLocator(charge.id(), unitId);
        if (existing.isPresent()) {
            if (contentBlocked(unitId)) {
                eraseLocator(charge.id(), unitId);
                return Optional.empty();
            }
            return existing;
        }
        String rawToken = newToken();
        JointCharge rotated = jointCharges.save(
                charge.rotateBriefingToken(unitId, sha256(rawToken), now));
        String link = base + "/briefing/" + rawToken;
        rememberLocator(charge.id(), unitId, link, now);
        if (contentBlocked(unitId)) {
            restoreJointHash(rotated, unitId, item.orElseThrow().briefingTokenHash(), now);
            eraseLocator(charge.id(), unitId);
            return Optional.empty();
        }
        return Optional.of(link);
    }

    /**
     * The retention tombstone is authoritative for the unit. A missing gateway
     * or a failed read fails closed instead of trusting a stale released link.
     */
    private boolean contentBlocked(String unitId) {
        if (retentions == null) {
            return true;
        }
        try {
            return retentions.findByContractingUnitId(unitId)
                    .filter(BriefingRetention::blocksContentAccess)
                    .isPresent();
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    private void restoreSingleHash(PaymentCharge rotated, String previousHash, Instant now) {
        try {
            charges.save(rotated.rotateBriefingToken(previousHash, now));
        } catch (RuntimeException ignored) {
            // The new locator is erased below; failing to restore the hash
            // leaves only a hash with no usable locator, never resurrected content.
        }
    }

    private void restoreJointHash(JointCharge rotated, String unitId, String previousHash, Instant now) {
        try {
            jointCharges.save(rotated.rotateBriefingToken(unitId, previousHash, now));
        } catch (RuntimeException ignored) {
            // Same fail-closed boundary as the single-unit path.
        }
    }

    private void eraseLocator(String chargeId, String unitId) {
        if (locators == null) {
            return;
        }
        try {
            locators.erase(chargeId, unitId);
        } catch (RuntimeException ignored) {
            // The charge hash remains unusable without a stored locator.
        }
    }

    private Optional<String> existingLocator(String chargeId, String unitId) {
        if (locators == null) {
            return Optional.empty();
        }
        try {
            return locators.resolve(chargeId, unitId)
                    .filter(value -> !value.isBlank());
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    private void rememberLocator(String chargeId, String unitId, String link, Instant now) {
        if (locators == null) {
            return;
        }
        try {
            locators.replace(chargeId, unitId, link, now);
        } catch (RuntimeException ignored) {
            // The direct reply remains valid; a notice path can still fail
            // closed later if it cannot resolve its own copy.
        }
    }

    private String baseUrl() {
        String value = properties.getBriefingBaseUrl();
        if (value == null || value.isBlank()) {
            return "";
        }
        String base = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        return base.startsWith("https://") || base.startsWith("http://") ? base : "";
    }

    private static String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("unable to hash briefing locator", failure);
        }
    }
}
