package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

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

    /** When notices own the encrypted locator, keep that copy in sync. */
    public void setBriefingLocatorVault(BriefingLocatorVault locators) {
        this.locators = locators;
    }

    /** Authoritative unit disposition guard; absent means fail closed. */
    public void setBriefingRetentionGateway(BriefingRetentionGateway retentions) {
        this.retentions = retentions;
    }

    /**
     * Rotates only the current released locator for the conversation's unit.
     * Empty means there is no released briefing to reissue; callers must not
     * turn that into a link, a guessed unit or a promise.
     */
    public Optional<String> reissueCurrentLink(String contactId, Instant now) {
        Objects.requireNonNull(contactId, "contactId");
        Objects.requireNonNull(now, "now");
        String base = baseUrl();
        if (base.isEmpty()) {
            return Optional.empty();
        }
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElse(null);
        if (conversation == null || conversation.contractingUnitId() == null) {
            return Optional.empty();
        }
        String unitId = conversation.contractingUnitId();
        Optional<String> current = reissueUnit(conversation, unitId, base, now);
        if (current.isPresent()) {
            return current;
        }
        if (unitHasCharge(contactId, unitId)) {
            return Optional.empty();
        }
        // A recurring purchase projects the new unit onto the conversation.
        // If that unit has no released briefing yet, reissue the most recent
        // released briefing from an earlier order of the same conversation.
        List<PaymentCharge> releasedUnits = charges.findByConversationId(conversation.id()).stream()
                .filter(PaymentCharge::released)
                .filter(charge -> !charge.contractingUnitId().equals(unitId))
                .toList();
        for (int index = releasedUnits.size() - 1; index >= 0; index--) {
            PaymentCharge charge = releasedUnits.get(index);
            Optional<String> reissued = reissueUnit(conversation, charge.contractingUnitId(), base, now);
            if (reissued.isPresent()) {
                return reissued;
            }
        }
        List<JointCharge> releasedJoints = jointCharges.findByContactId(contactId).stream()
                .filter(JointCharge::released)
                .toList();
        for (int index = releasedJoints.size() - 1; index >= 0; index--) {
            JointCharge charge = releasedJoints.get(index);
            for (JointChargeItem item : charge.items()) {
                if (item.contractingUnitId().equals(unitId) || !item.released()) {
                    continue;
                }
                if (contentBlocked(item.contractingUnitId())) {
                    continue;
                }
                Optional<String> reissued = reissueJointItem(charge, item.contractingUnitId(), base, now);
                if (reissued.isPresent()) {
                    return reissued;
                }
            }
        }
        return Optional.empty();
    }

    private boolean unitHasCharge(String contactId, String unitId) {
        if (charges.findCurrentByContractingUnitId(unitId).isPresent()) {
            return true;
        }
        return jointCharges.findByContactId(contactId).stream()
                .anyMatch(charge -> charge.itemByContractingUnitId(unitId).isPresent());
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
