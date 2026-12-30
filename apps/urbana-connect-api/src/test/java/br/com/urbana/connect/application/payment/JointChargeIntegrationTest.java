package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.infrastructure.persistence.mongodb.MongoExclusiveOperation;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeItemStatus;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public-API seam for the joint-charge slice: several explicitly accepted
 * units, one itemized provider charge, per-unit release evidence, safe
 * revisions and manual review of late payments on superseded charges.
 */
@SpringBootTest(properties = {
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "urbana.payments.briefing-base-url=http://localhost:8080",
        "urbana.payments.poc-api.enabled=true",
        "urbana.payments.poc-api.token=test-poc-token"
})
@AutoConfigureMockMvc
@Testcontainers
class JointChargeIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final String CONTACT_ALIAS = "ana";
    private static final String CONTACT_ID = "poc:" + CONTACT_ALIAS;
    private static final String POC_TOKEN = "test-poc-token";
    private static final String WEBHOOK_TOKEN = "test-webhook-token-0123456789abcdef";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp71"));
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private MutableClock clock;

    @Autowired
    private ReceptionConversationGateway conversations;

    @Autowired
    private TermsConsentAuditGateway audits;

    @Autowired
    private FiscalProfileGateway fiscalProfiles;

    @Autowired
    private JointChargeGateway jointCharges;

    @Autowired
    private PaymentChargeGateway unitCharges;

    @Autowired
    private BriefingPageService briefingPageService;

    @Autowired
    private FakeAsaasPaymentGateway asaas;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "joint_charges");
        mongoTemplate.remove(new Query(), "payment_charges");
        mongoTemplate.remove(new Query(), "payment_events");
        mongoTemplate.remove(new Query(), "payment_fiscal_profiles");
        mongoTemplate.remove(new Query(), "briefing_release_notices");
        mongoTemplate.remove(new Query(), "reception_terms_consent_audits");
        mongoTemplate.remove(new Query(), "reception_conversations");
        clock.set(NOW);
        asaas.reset();
    }

    @Test
    void aSecondInstanceCannotStartAnotherOperationForTheSameOrder() {
        var first = new MongoExclusiveOperation(mongoTemplate);
        var second = new MongoExclusiveOperation(mongoTemplate);
        String key = "payment:" + CONTACT_ID;

        assertThatThrownBy(() -> first.run(key, () -> {
            assertThat(first.run(key, () -> "nested")).isEqualTo("nested");
            assertThatThrownBy(() -> second.run(key, () -> "concurrent"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("another operation is in progress");
            throw new IllegalArgumentException("failed checkout");
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("failed checkout");

        assertThat(second.run(key, () -> "retry")).isEqualTo("retry");

    }

    @Test
    void aStaleWebhookSnapshotCannotRelockReleasedBriefings() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        var joint = jointCharges.findById(createJoint(List.of("terms-sala-1", "terms-quarto-1"))
                .get("chargeId").asText()).orElseThrow();
        var unit = unitCharges.create(PaymentCharge.pendingCreation("unit-charge", "conversation-1",
                "contact-1", "unit-standalone", "DECOR_INTERIORES", "terms-1", "terms",
                new BigDecimal("400.00"), "unit-hash", "unit-idem", NOW));
        var awaitingUnit = unitCharges.save(unit.activate(
                new AsaasPixCharge("pay-unit", "PENDING", null, null, null, null), NOW));

        assertThat(jointCharges.markReleased(joint.id(), "RECEIVED", NOW)).isTrue();
        assertThat(unitCharges.markReleased(awaitingUnit.id(), "RECEIVED", NOW)).isTrue();

        assertThatThrownBy(() -> jointCharges.save(joint.recordProviderStatus("PENDING", NOW)))
                .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        assertThatThrownBy(() -> unitCharges.save(awaitingUnit.recordProviderStatus("PENDING", NOW)))
                .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        assertThat(jointCharges.findById(joint.id())).hasValueSatisfying(stored -> {
            assertThat(stored.released()).isTrue();
            assertThat(stored.items()).allMatch(item -> item.released());
        });
        assertThat(unitCharges.findById(awaitingUnit.id())).hasValueSatisfying(stored ->
                assertThat(stored.released()).isTrue());
    }

    @Test
    void aReleasedJointChargeAllowsTheNextJointPurchaseForTheSameContactWithRealIndexes() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode created = createJoint(List.of("terms-sala-1", "terms-quarto-1"));
        String firstId = created.get("chargeId").asText();
        assertThat(jointCharges.markReleased(firstId, "RECEIVED", NOW)).isTrue();
        JointCharge released = jointCharges.findById(firstId).orElseThrow();
        List<JointChargeItem> nextItems = released.items().stream()
                .map(item -> new JointChargeItem(item.itemId() + "-2", item.contractingUnitId(),
                        item.conversationId(), item.serviceType(), item.serviceName(),
                        item.environmentLabel(), item.environmentSourceMessageId(),
                        item.termsPresentationId(), item.termsResource(), item.termsVersion(),
                        item.acceptanceMessageId(), item.acceptanceEventId(), item.acceptanceTextExact(),
                        item.acceptedAt(), item.amount(), item.briefingTokenHash() + "-2",
                        JointChargeItemStatus.PENDING_CREATION, false, null, null))
                .toList();
        JointCharge second = new JointCharge("joint-second", released.provider(), null,
                released.contactId(), released.conversationId(), nextItems, released.expectedAmount(),
                released.billingType(), JointChargeStatus.PENDING_CREATION, true,
                "asaas-joint:joint-second", "joint-second-idempotency", null, null, null, null,
                "PENDING", null, null, false, null, null, NOW.plusSeconds(5), NOW.plusSeconds(5), null, 0);

        JointCharge stored = jointCharges.create(second);

        assertThat(stored.id()).isEqualTo("joint-second");
        assertThat(jointCharges.findByContactId(CONTACT_ID)).hasSize(2);
        assertThat(jointCharges.findById(firstId).orElseThrow().status())
                .isEqualTo(JointChargeStatus.RELEASED);
        assertThat(jointCharges.findCurrentByContactId(CONTACT_ID).orElseThrow().id())
                .isEqualTo("joint-second");
    }

    @Test
    void theJointEndpointRequiresAtLeastTwoDistinctPresentations() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));

        postJoint(List.of("terms-sala-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYMENT_REQUEST"));
        postJoint(List.of("terms-sala-1", "terms-sala-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYMENT_REQUEST"));
        assertThat(asaas.requests).isEmpty();
    }

    @Test
    void anOlderAcceptanceCannotAuthorizeAUnitThatHasNewerEvidence() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-old", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(30), NOW.minusSeconds(20));
        acceptedEvidence("terms-sala-new", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(19), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));

        postJoint(List.of("terms-sala-old", "terms-quarto-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));
        assertThat(asaas.requests).isEmpty();
    }

    @Test
    void createsOneItemizedChargeForTwoIndividuallyAcceptedUnitsAndKeepsEachBriefingLocked() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));

        JsonNode charge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));

        assertThat(charge.get("status").asText()).isEqualTo(JointChargeStatus.AWAITING_PAYMENT.name());
        assertThat(charge.get("totalAmount").decimalValue()).isEqualByComparingTo("650.00");
        assertThat(charge.get("itemizedSummary").asText())
                .contains("Decor Interiores", "sala", "R$ 400,00")
                .contains("Decor Pintura", "quarto", "R$ 250,00")
                .contains("Total: R$ 650,00");
        assertThat(charge.get("items").size()).isEqualTo(2);
        assertThat(charge.get("items").get(0).get("briefingUrl").asText()).isNotBlank();
        assertThat(charge.get("items").get(1).get("briefingUrl").asText()).isNotBlank();

        assertThat(asaas.requests).hasSize(1);
        PixChargeRequest request = asaas.requests.getFirst();
        assertThat(request.value()).isEqualByComparingTo("650.00");
        assertThat(request.externalReference()).isEqualTo(charge.get("chargeId").asText());
        assertThat(request.description())
                .contains("Decor Interiores", "sala", "R$ 400,00")
                .contains("Decor Pintura", "quarto", "R$ 250,00")
                .contains("Total: R$ 650,00");

        JsonNode sala = item(charge, "unit-sala");
        JsonNode quarto = item(charge, "unit-quarto");
        mvc.perform(get(briefingPath(sala))).andExpect(status().isLocked());
        mvc.perform(get(briefingPath(quarto))).andExpect(status().isLocked());

        BriefingPageService.BriefingAccess salaAccess = briefingPageService.access(
                tokenFromBriefingPath(briefingPath(sala)));
        BriefingPageService.BriefingAccess quartoAccess = briefingPageService.access(
                tokenFromBriefingPath(briefingPath(quarto)));
        assertThat(salaAccess.scope()).isEqualTo("JOINT_ITEM");
        assertThat(salaAccess.contractingUnitId()).isEqualTo("unit-sala");
        assertThat(salaAccess.serviceType()).isEqualTo("DECOR_INTERIORES");
        assertThat(quartoAccess.contractingUnitId()).isEqualTo("unit-quarto");
        assertThat(quartoAccess.serviceType()).isEqualTo("DECOR_PINTURA");
    }

    @Test
    void fullPaymentReleasesEachUnitWithItsOwnEvidenceAndDuplicateEventsDoNotRepeatTheTransition()
            throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode charge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));
        String chargeId = charge.get("chargeId").asText();
        String providerId = charge.get("providerChargeId").asText();
        String salaPath = briefingPath(item(charge, "unit-sala"));
        String quartoPath = briefingPath(item(charge, "unit-quarto"));

        clock.set(NOW.plusSeconds(10));
        webhook(event("evt-pending", "PAYMENT_CREATED", providerId, "PENDING", "650.00", chargeId,
                "PIX")).andExpect(status().isOk());
        mvc.perform(get(salaPath)).andExpect(status().isLocked());
        mvc.perform(get(quartoPath)).andExpect(status().isLocked());

        clock.set(NOW.plusSeconds(20));
        webhook(event("evt-received", "PAYMENT_RECEIVED", providerId, "RECEIVED", "650.00", chargeId,
                "PIX"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("RELEASED"));

        mvc.perform(get(salaPath))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Pagamento confirmado")));
        mvc.perform(get(quartoPath))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Pagamento confirmado")));

        JsonNode released = currentJoint();
        assertThat(released.get("status").asText()).isEqualTo(JointChargeStatus.RELEASED.name());
        for (JsonNode releasedItem : released.get("items")) {
            assertThat(releasedItem.get("status").asText()).isEqualTo("RELEASED");
            assertThat(releasedItem.get("releasedAt").asText()).isNotBlank();
        }
        assertThat(conversations.findByContactId(CONTACT_ID).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);

        String firstReleasedAt = item(released, "unit-sala").get("releasedAt").asText();
        clock.set(NOW.plusSeconds(30));
        webhook(event("evt-received", "PAYMENT_RECEIVED", providerId, "RECEIVED", "650.00", chargeId,
                "PIX")).andExpect(status().isOk());
        webhook(event("evt-received-other-id", "PAYMENT_RECEIVED", providerId, "RECEIVED", "650.00",
                chargeId, "PIX")).andExpect(status().isOk());

        JsonNode afterDuplicates = currentJoint();
        assertThat(item(afterDuplicates, "unit-sala").get("releasedAt").asText()).isEqualTo(firstReleasedAt);
        assertThat(asaas.requests).hasSize(1);
    }

    @Test
    void changingTheItemsRequiresFreshAcceptanceAndSafelyCancelsTheSupersededCharge() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode oldCharge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));
        String oldChargeId = oldCharge.get("chargeId").asText();
        String oldProviderId = oldCharge.get("providerChargeId").asText();
        String oldSalaPath = briefingPath(item(oldCharge, "unit-sala"));

        clock.set(NOW.plusSeconds(5));
        acceptedEvidence("terms-sala-stale", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(8));
        acceptedEvidence("terms-quarto-stale", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(7));
        postJoint(List.of("terms-sala-stale", "terms-quarto-stale"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FRESH_ACCEPTANCE_REQUIRED"));
        assertThat(asaas.requests).hasSize(1);
        assertThat(asaas.canceledProviderIds).isEmpty();

        clock.set(NOW.plusSeconds(20));
        acceptedEvidence("terms-sala-2", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.plusSeconds(10), NOW.plusSeconds(11));
        acceptedEvidence("terms-varanda-2", "unit-varanda", "DECOR_PINTURA", "varanda",
                NOW.plusSeconds(10), NOW.plusSeconds(12));
        JsonNode replacement = createJoint(List.of("terms-sala-2", "terms-varanda-2"));

        assertThat(replacement.get("chargeId").asText()).isNotEqualTo(oldChargeId);
        assertThat(replacement.get("totalAmount").decimalValue()).isEqualByComparingTo("650.00");
        assertThat(asaas.canceledProviderIds).containsExactly(oldProviderId);
        assertThat(asaas.requests).hasSize(2);

        JsonNode history = history();
        JsonNode oldInHistory = historyCharge(history, oldChargeId);
        assertThat(oldInHistory.get("status").asText()).isEqualTo(JointChargeStatus.SUPERSEDED.name());
        assertThat(oldInHistory.get("supersededByChargeId").asText())
                .isEqualTo(replacement.get("chargeId").asText());
        assertThat(item(oldInHistory, "unit-sala").get("evidence").get("termsPresentationId").asText())
                .isEqualTo("terms-sala-1");
        assertThat(item(oldInHistory, "unit-quarto").get("evidence").get("termsPresentationId").asText())
                .isEqualTo("terms-quarto-1");

        JsonNode current = currentJoint();
        assertThat(current.get("chargeId").asText()).isEqualTo(replacement.get("chargeId").asText());
        assertThat(current.get("status").asText()).isEqualTo(JointChargeStatus.AWAITING_PAYMENT.name());
        assertThat(current.get("itemizedSummary").asText()).contains("varanda");
        mvc.perform(get(oldSalaPath)).andExpect(status().isLocked());
        mvc.perform(get(briefingPath(item(replacement, "unit-sala")))).andExpect(status().isLocked());
    }

    @Test
    void aLatePaymentOnTheSupersededChargeIsRecordedForManualReviewWithoutReleasingTheReplacement()
            throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode oldCharge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));
        String oldProviderId = oldCharge.get("providerChargeId").asText();
        String oldChargeId = oldCharge.get("chargeId").asText();

        clock.set(NOW.plusSeconds(20));
        acceptedEvidence("terms-sala-2", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.plusSeconds(10), NOW.plusSeconds(11));
        acceptedEvidence("terms-quarto-2", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.plusSeconds(10), NOW.plusSeconds(12));
        JsonNode replacement = createJoint(List.of("terms-sala-2", "terms-quarto-2"));

        clock.set(NOW.plusSeconds(30));
        webhook(event("evt-old-paid", "PAYMENT_RECEIVED", oldProviderId, "RECEIVED", "650.00",
                oldChargeId, "PIX"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUPERSEDED_REVIEW"));

        JsonNode oldInHistory = historyCharge(history(), oldChargeId);
        assertThat(oldInHistory.get("status").asText()).isEqualTo(JointChargeStatus.PAID_ON_SUPERSEDED.name());
        assertThat(oldInHistory.get("requiresHumanReview").asBoolean()).isTrue();
        assertThat(oldInHistory.get("reviewReason").asText()).isEqualTo("PAYMENT_ON_SUPERSEDED_CHARGE");
        assertThat(oldInHistory.get("paidAmount").decimalValue()).isEqualByComparingTo("650.00");
        assertThat(oldInHistory.get("paidAt").asText()).isNotBlank();

        JsonNode current = currentJoint();
        assertThat(current.get("chargeId").asText()).isEqualTo(replacement.get("chargeId").asText());
        assertThat(current.get("status").asText()).isEqualTo(JointChargeStatus.AWAITING_PAYMENT.name());
        assertThat(current.get("released").asBoolean()).isFalse();
        mvc.perform(get(briefingPath(item(replacement, "unit-sala")))).andExpect(status().isLocked());
        assertThat(asaas.refundRequests).isZero();
    }

    @Test
    void providerConfirmationDuringHumanOwnershipUpdatesThePanelWithoutAnOutboundMessage() throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode charge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));

        ReceptionConversation conversation = conversations.findByContactId(CONTACT_ID).orElseThrow();
        conversation = conversations.save(conversation.requestHumanHandoff(
                "cliente pediu a arquiteta", NOW.plusSeconds(10)));
        conversations.save(conversation.beginResume("resume-1", "idem-1", "sha256:abc", 1,
                NOW.plusSeconds(11)));

        clock.set(NOW.plusSeconds(20));
        webhook(event("evt-human-paid", "PAYMENT_RECEIVED", charge.get("providerChargeId").asText(),
                "RECEIVED", "650.00", charge.get("chargeId").asText(), "PIX"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("RELEASED"));

        ReceptionConversation updated = conversations.findByContactId(CONTACT_ID).orElseThrow();
        assertThat(updated.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(updated.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(updated.handoffReason()).isEqualTo("cliente pediu a arquiteta");
        assertThat(updated.resumeStatus()).isEqualTo(ResumeStatus.SYNCHRONIZING);
        assertThat(updated.resumeId()).isEqualTo("resume-1");
        verifyNoInteractions(whatsapp);
    }

    @Test
    void aConfirmedCapturePreservesTheReviewBarrierAfterAFailedCancellation()
            throws Exception {
        seedConversation();
        acceptedEvidence("terms-sala-1", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("terms-quarto-1", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        JsonNode oldCharge = createJoint(List.of("terms-sala-1", "terms-quarto-1"));
        String oldChargeId = oldCharge.get("chargeId").asText();
        String oldProviderId = oldCharge.get("providerChargeId").asText();

        clock.set(NOW.plusSeconds(20));
        acceptedEvidence("terms-sala-2", "unit-sala", "DECOR_INTERIORES", "sala",
                NOW.plusSeconds(10), NOW.plusSeconds(11));
        acceptedEvidence("terms-quarto-2", "unit-quarto", "DECOR_PINTURA", "quarto",
                NOW.plusSeconds(10), NOW.plusSeconds(12));
        asaas.cancelFailuresRemaining = 1;

        postJoint(List.of("terms-sala-2", "terms-quarto-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CHARGE_CANCELLATION_REQUIRES_REVIEW"));

        JsonNode oldInHistory = historyCharge(history(), oldChargeId);
        assertThat(oldInHistory.get("status").asText()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED.name());
        assertThat(oldInHistory.get("current").asBoolean()).isTrue();
        assertThat(oldInHistory.get("requiresHumanReview").asBoolean()).isTrue();
        assertThat(asaas.canceledProviderIds).doesNotContain(oldProviderId);
        assertThat(asaas.canceledProviderIds).isEmpty();
        assertThat(asaas.requests).hasSize(1);
        assertThat(jointCharges.findCurrentByContactId(CONTACT_ID).orElseThrow().id())
                .isEqualTo(oldChargeId);

        clock.set(NOW.plusSeconds(30));
        webhook(event("evt-blocked-paid", "PAYMENT_RECEIVED", oldProviderId, "RECEIVED", "650.00",
                oldChargeId, "PIX"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("REVIEW_REQUIRED"));

        JointCharge current = jointCharges.findCurrentByContactId(CONTACT_ID).orElseThrow();
        assertThat(current.id()).isEqualTo(oldChargeId);
        assertThat(current.status()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED);
        assertThat(current.reviewReason()).isEqualTo(oldInHistory.get("reviewReason").asText());
        assertThat(current.requiresHumanReview()).isTrue();
        assertThat(current.paidAmount()).isEqualByComparingTo("650.00");
        assertThat(current.paidAt()).isEqualTo(clock.instant());
        assertThat(current.providerStatus()).isEqualTo("RECEIVED");
        assertThat(current.released()).isFalse();
        mvc.perform(get(briefingPath(item(oldCharge, "unit-sala")))).andExpect(status().isLocked());
    }

    private void seedConversation() {
        ReceptionConversation conversation = conversations.save(ReceptionConversation.start(
                "conversation-1", CONTACT_ID, NOW));
        conversation = conversations.save(conversation.bindContractingUnit(
                "unit-quarto", "quarto", "environment-message-quarto", NOW.plusSeconds(1)));
        conversation = conversations.save(conversation.selectService(
                "DECOR_PINTURA", NOW.plusSeconds(2)));
        conversation = conversations.save(conversation.presentTerms(NOW.plusSeconds(3)));
        conversation = conversations.save(conversation.activateTermsConsent(
                "terms-quarto-1", NOW.plusSeconds(4)));
        ReceptionConversation current = conversations.save(conversation.acceptTerms(NOW.plusSeconds(5)));
        fiscalProfiles.save(FiscalProfile.create("fiscal-conversation-1", current.id(), CONTACT_ID,
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW));
    }

    private TermsConsentAudit acceptedEvidence(String presentationId, String unitId, String serviceType,
                                               String environment, Instant presentedAt,
                                               Instant acceptedAt) {
        ReceptionConversation conversation = conversations.findByContactId(CONTACT_ID).orElseThrow();
        TermsConsentAudit presented = new TermsConsentAudit(presentationId, conversation.id(), CONTACT_ID,
                "turn-" + presentationId, unitId, environment, "environment-message-" + unitId,
                serviceType, "https://fixtures.urbana.local/terms/"
                + serviceType.toLowerCase().replace('_', '-'), "v1", "invoke-" + presentationId,
                "outbound-" + presentationId, presentedAt, null, null, null, null, presentedAt,
                TermsConsentStatus.PRESENTED, conversation.version(), null);
        audits.savePresentationIfAbsent(presented);
        return audits.acceptIfPresented(presentationId, "acceptance-event-" + presentationId,
                "acceptance-message-" + presentationId, "Aceito os termos",
                conversation.version(), acceptedAt);
    }

    private JsonNode createJoint(List<String> presentationIds) throws Exception {
        String body = postJoint(presentationIds)
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private ResultActions postJoint(List<String> presentationIds) throws Exception {
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode ids = request.putArray("termsPresentationIds");
        presentationIds.forEach(ids::add);
        request.put("method", "PIX");
        return mvc.perform(post("/api/poc/payments/joint-charges/" + CONTACT_ALIAS)
                .header("Authorization", "Bearer " + POC_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(request)));
    }

    private JsonNode currentJoint() throws Exception {
        String body = mvc.perform(get("/api/poc/payments/joint-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private JsonNode history() throws Exception {
        String body = mvc.perform(get("/api/poc/payments/joint-charges/" + CONTACT_ALIAS + "/history")
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private static JsonNode historyCharge(JsonNode history, String chargeId) {
        for (JsonNode charge : history) {
            if (chargeId.equals(charge.get("chargeId").asText())) {
                return charge;
            }
        }
        throw new AssertionError("charge not found in history: " + chargeId);
    }

    private static JsonNode item(JsonNode charge, String unitId) {
        for (JsonNode item : charge.get("items")) {
            if (unitId.equals(item.get("contractingUnitId").asText())) {
                return item;
            }
        }
        throw new AssertionError("item not found: " + unitId);
    }

    private static String briefingPath(JsonNode item) {
        return URI.create(item.get("briefingUrl").asText()).getPath();
    }

    private static String tokenFromBriefingPath(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private ResultActions webhook(JsonNode event) throws Exception {
        return mvc.perform(post("/api/payments/asaas/webhook")
                .header("asaas-access-token", WEBHOOK_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(event)));
    }

    private JsonNode event(String eventId, String eventType, String providerId, String status,
                           String value, String externalReference, String billingType) {
        return objectMapper.createObjectNode()
                .put("id", eventId)
                .put("event", eventType)
                .set("payment", objectMapper.createObjectNode()
                        .put("object", "payment")
                        .put("id", providerId)
                        .put("customer", "cus_test_sandbox")
                        .put("value", new BigDecimal(value))
                        .put("billingType", billingType)
                        .put("status", status)
                        .put("externalReference", externalReference)
                        .put("deleted", false));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeProviderConfiguration {
        @Bean
        @Primary
        TermsDocumentPolicy testTermsDocumentPolicy() {
            return TestTermsDocuments.policy();
        }

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeAsaasPaymentGateway fakeAsaasPaymentGateway() {
            return new FakeAsaasPaymentGateway();
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    static final class FakeAsaasPaymentGateway implements AsaasPaymentGateway {
        private final List<PixChargeRequest> requests = new ArrayList<>();
        private final List<String> canceledProviderIds = new ArrayList<>();
        private int sequence;
        private int cancelFailuresRemaining;
        private int refundRequests;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            return new AsaasCustomer("cus_fiscal_1", request.name(), request.taxId());
        }

        @Override
        public boolean supportsCancellation() {
            return true;
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            requests.add(request);
            sequence++;
            String providerId = "pay_joint_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX-COPY-PASTE",
                    "encoded-image", Instant.parse("2026-11-20T23:59:59Z"));
        }

        @Override
        public void cancelCharge(String providerChargeId) {
            if (cancelFailuresRemaining > 0) {
                cancelFailuresRemaining--;
                throw new PaymentProviderUnavailableException("Asaas rejected the payment removal");
            }
            if (!canceledProviderIds.contains(providerChargeId)) {
                canceledProviderIds.add(providerChargeId);
            }
        }

        void reset() {
            requests.clear();
            canceledProviderIds.clear();
            sequence = 0;
            cancelFailuresRemaining = 0;
            refundRequests = 0;
        }
    }

    @SuppressWarnings("unused")
    private static LocalDate dueDate() {
        return LocalDate.of(2026, 11, 20);
    }
}
