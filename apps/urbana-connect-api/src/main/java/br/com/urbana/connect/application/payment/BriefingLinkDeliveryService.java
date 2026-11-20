package br.com.urbana.connect.application.payment;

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

        Optional<PaymentCharge> single = charges.findCurrentByContractingUnitId(unitId);
        if (single.isPresent()) {
            PaymentCharge charge = single.orElseThrow();
            if (!charge.released()) {
                return Optional.empty();
            }
            Optional<String> existing = existingLocator(charge.id(), unitId);
            if (existing.isPresent()) {
                return existing;
            }
            String rawToken = newToken();
            charges.save(charge.rotateBriefingToken(sha256(rawToken), now));
            String link = base + "/briefing/" + rawToken;
            rememberLocator(charge.id(), unitId, link, now);
            return Optional.of(link);
        }

        Optional<JointCharge> joint = jointCharges.findCurrentByContactId(contactId);
        if (joint.isEmpty()) {
            return Optional.empty();
        }
        JointCharge charge = joint.orElseThrow();
        Optional<JointChargeItem> item = charge.itemByContractingUnitId(unitId);
        if (item.isEmpty() || !item.orElseThrow().released()) {
            return Optional.empty();
        }
        Optional<String> existing = existingLocator(charge.id(), unitId);
        if (existing.isPresent()) {
            return existing;
        }
        String rawToken = newToken();
        jointCharges.save(charge.rotateBriefingToken(unitId, sha256(rawToken), now));
        String link = base + "/briefing/" + rawToken;
        rememberLocator(charge.id(), unitId, link, now);
        return Optional.of(link);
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
