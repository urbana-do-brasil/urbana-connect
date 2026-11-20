package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class BriefingLinkDeliveryServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final String CONTACT = "contact-1";
    private static final String UNIT = "unit-1";
    private static final String BASE = "https://briefing.urbana.test";

    @Test
    void reissuesOnlyTheCurrentReleasedUnitAndInvalidatesThePreviousHash() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(conversations, charges,
                new MemoryJointCharges(), properties(BASE));

        Optional<String> url = service.reissueCurrentLink(CONTACT, NOW);

        assertThat(url).isPresent();
        assertThat(url.orElseThrow()).startsWith(BASE + "/briefing/");
        String token = URI.create(url.orElseThrow()).getPath().substring("/briefing/".length());
        assertThat(charges.current.briefingTokenHash()).isNotEqualTo("old-hash");
        assertThat(charges.current.briefingTokenHash()).isEqualTo(hash(token));
        assertThat(new BriefingPageService(charges, null).view(token).found()).isTrue();
        assertThat(new BriefingPageService(charges, null).view("wrong-token").found()).isFalse();
    }

    @Test
    void reissuesOnlyTheConversationUnitInsideAReleasedJointCharge() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        MemoryJointCharges jointCharges = new MemoryJointCharges(releasedJointCharge());
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(conversations, charges,
                jointCharges, properties(BASE));

        Optional<String> url = service.reissueCurrentLink(CONTACT, NOW);

        assertThat(url).isPresent();
        assertThat(jointCharges.current.itemByContractingUnitId(UNIT).orElseThrow().briefingTokenHash())
                .isNotEqualTo("hash-sala");
        assertThat(jointCharges.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
    }

    @Test
    void refusesToReissueBeforeReleaseWithoutTouchingTheHash() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingCharge();
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(
                new MemoryConversations(conversation()), charges, new MemoryJointCharges(),
                properties(BASE));

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    @Test
    void refusesToGuessWithoutAConversationOrAValidPublicBase() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        assertThat(new BriefingLinkDeliveryService(new MemoryConversations(null), charges,
                new MemoryJointCharges(), properties(BASE)).reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(new BriefingLinkDeliveryService(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), properties("not-a-url")).reissueCurrentLink(CONTACT, NOW))
                .isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    private static ReceptionConversation conversation() {
        return ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .bindContractingUnit(UNIT, "sala", "environment-message", NOW);
    }

    private static PaymentCharge releasedCharge(String hash) {
        return pendingCharge(hash).activate(new AsaasPixCharge("pay-1", "PENDING",
                "https://sandbox.asaas.com/i/pay-1", "PIX", null, null), NOW)
                .release("RECEIVED", NOW.plusSeconds(10));
    }

    private static JointCharge releasedJointCharge() {
        return JointCharge.pendingCreation("joint-1", CONTACT, "conversation-1",
                        List.of(draft(UNIT, "sala", "DECOR_INTERIORES"),
                                draft("unit-quarto", "quarto", "DECOR_PINTURA")),
                        java.util.Map.of(UNIT, "hash-sala", "unit-quarto", "hash-quarto"),
                        "joint-idem", NOW)
                .activate(new AsaasPixCharge("pay-joint", "PENDING",
                        "https://sandbox.asaas.com/i/pay-joint", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));
    }

    private static JointChargeItemDraft draft(String unitId, String environment, String serviceType) {
        return new JointChargeItemDraft(unitId, "conversation-1", serviceType, serviceType,
                environment, "environment-message-" + unitId, "terms-" + unitId,
                "https://fixtures.urbana.local/terms/" + serviceType.toLowerCase(),
                "v1", "acceptance-message-" + unitId, "acceptance-event-" + unitId,
                "Aceito os termos", NOW.minusSeconds(10), new BigDecimal("400.00"));
    }

    private static PaymentCharge pendingCharge() {
        return pendingCharge("old-hash");
    }

    private static PaymentCharge pendingCharge(String hash) {
        return PaymentCharge.pendingCreation("charge-1", "conversation-1", CONTACT, UNIT,
                "DECOR_INTERIORES", "terms-1", "https://fixtures.urbana.local/terms",
                new BigDecimal("400.00"), hash, "idem-1", NOW);
    }

    private static PaymentProperties properties(String baseUrl) {
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl(baseUrl);
        return properties;
    }

    private static String hash(String token) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static final class MemoryConversations implements ReceptionConversationGateway {
        private final ReceptionConversation conversation;

        private MemoryConversations(ReceptionConversation conversation) {
            this.conversation = conversation;
        }

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.ofNullable(conversation);
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            return conversation;
        }
    }

    private static final class MemoryCharges implements PaymentChargeGateway {
        private PaymentCharge current;
        private final List<String> hashes = new ArrayList<>();

        @Override
        public Optional<PaymentCharge> findById(String id) {
            return Optional.ofNullable(current);
        }

        @Override
        public Optional<PaymentCharge> findByIdempotencyKey(String idempotencyKey) {
            return Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findCurrentByContractingUnitId(String contractingUnitId) {
            return Optional.ofNullable(current);
        }

        @Override
        public Optional<PaymentCharge> findByProviderChargeId(String providerChargeId) {
            return Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findByBriefingTokenHash(String briefingTokenHash) {
            return current != null && current.briefingTokenHash().equals(briefingTokenHash)
                    ? Optional.of(current) : Optional.empty();
        }

        @Override
        public List<PaymentCharge> findByConversationId(String conversationId) {
            return current == null ? List.of() : List.of(current);
        }

        @Override
        public PaymentCharge create(PaymentCharge charge) {
            current = charge;
            return charge;
        }

        @Override
        public PaymentCharge save(PaymentCharge charge) {
            current = charge;
            hashes.add(charge.briefingTokenHash());
            return charge;
        }

        @Override
        public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            return false;
        }
    }

    private static final class MemoryJointCharges implements JointChargeGateway {
        private JointCharge current;

        private MemoryJointCharges() {
        }

        private MemoryJointCharges(JointCharge current) {
            this.current = current;
        }

        @Override public Optional<JointCharge> findById(String id) { return Optional.ofNullable(current); }
        @Override public Optional<JointCharge> findByIdempotencyKey(String key) { return Optional.empty(); }
        @Override public Optional<JointCharge> findCurrentByContactId(String contactId) {
            return Optional.ofNullable(current);
        }
        @Override public Optional<JointCharge> findByProviderChargeId(String id) { return Optional.empty(); }
        @Override public Optional<JointCharge> findByBriefingTokenHash(String hash) { return Optional.empty(); }
        @Override public List<JointCharge> findByContactId(String contactId) {
            return current == null ? List.of() : List.of(current);
        }
        @Override public JointCharge create(JointCharge charge) { return current = charge; }
        @Override public JointCharge save(JointCharge charge) { return current = charge; }
        @Override public boolean markReleased(String chargeId, String providerStatus, Instant now) { return false; }
    }
}
