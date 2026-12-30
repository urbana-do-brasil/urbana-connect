package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        BriefingLinkDeliveryService service = service(conversations, charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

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
        BriefingLinkDeliveryService service = service(conversations, charges,
                jointCharges, BASE, new MemoryRetentions());

        Optional<String> url = service.reissueCurrentLink(CONTACT, NOW);

        assertThat(url).isPresent();
        assertThat(jointCharges.current.itemByContractingUnitId(UNIT).orElseThrow().briefingTokenHash())
                .isNotEqualTo("hash-sala");
        assertThat(jointCharges.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
    }

    @Test
    void newOrderWithoutAChargeCanRecoverThePreviousReleasedSingleBriefing() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(newPurchase(), charges, new MemoryJointCharges(), BASE, new MemoryRetentions());

        assertThat(service.reissueCurrentLink(CONTACT, NOW.plusSeconds(30))).isPresent();
        assertThat(charges.saves).hasSize(1);
        assertThat(charges.current.briefingTokenHash()).isNotEqualTo("old-hash");
    }

    @Test
    void pendingNewOrderStillRecoversThePreviousReleasedBriefingWithoutTouchingItsCharge() {
        MemoryCharges charges = new MemoryCharges();
        charges.previousReleased = releasedCharge("old-hash");
        charges.current = PaymentCharge.pendingCreation("charge-new", "conversation-1", CONTACT,
                        "unit-new", "DECOR_INTERIORES", "terms-new",
                        "https://fixtures.urbana.local/terms", new BigDecimal("400.00"),
                        "new-hash", "idem-new", NOW.plusSeconds(20))
                .activate(new AsaasPixCharge("pay-new", "PENDING",
                        "https://sandbox.asaas.com/i/pay-new", "PIX", null, null), NOW.plusSeconds(21));
        var service = service(newPurchase(), charges, new MemoryJointCharges(), BASE, new MemoryRetentions());

        assertThat(service.reissueCurrentLink(CONTACT, NOW.plusSeconds(30))).isPresent();
        assertThat(charges.saves).hasSize(1);
        assertThat(charges.previousReleased.briefingTokenHash()).isNotEqualTo("old-hash");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
    }

    @Test
    void recurringOrderSkipsDisposedUnitsWhenRecoveringAnOlderJointBriefing() {
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var disposed = retention(UNIT, BriefingRetention.DISPOSED);
        var service = service(newPurchase(), new MemoryCharges(), joints, BASE, new MemoryRetentions(disposed));

        assertThat(service.reissueCurrentLink(CONTACT, NOW.plusSeconds(30))).isPresent();
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow().briefingTokenHash())
                .isEqualTo("hash-sala");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow().briefingTokenHash())
                .isNotEqualTo("hash-quarto");
    }

    @Test
    void explicitRequestSelectsTheRequestedUnitWhenJointBriefingsShareReleasedAt() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing do quarto?", NOW.plusSeconds(30));

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(result.environmentLabel()).isEqualTo("quarto");
        assertThat(result.unitId()).isEqualTo("unit-quarto");
        String token = tokenOf(result.linkOptional().orElseThrow());
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo(hash(token));
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
        assertThat(joints.saves).hasSize(1);
        assertThat(charges.saves).isEmpty();
    }

    @Test
    void genericRequestWithTwoEligibleJointBriefingsRequiresClarificationWithoutGuessing() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing?", NOW.plusSeconds(30));

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(result.linkOptional()).isEmpty();
        assertThat(result.options()).containsExactlyInAnyOrder("sala", "quarto");
        assertThat(result.pendingOptions()).containsExactly("varanda");
        assertThat(service.reissueCurrentLink(CONTACT, NOW.plusSeconds(30))).isEmpty();
        assertThat(joints.saves).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
    }

    @Test
    void explicitRequestForPendingNewUnitNeverFallsBackToAnotherBriefing() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da varanda?", NOW.plusSeconds(30));

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        assertThat(result.linkOptional()).isEmpty();
        assertThat(result.environmentLabel()).isEqualTo("varanda");
        assertThat(joints.saves).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
    }

    @Test
    void explicitRequestForEveryNonReleasedStateNeverFallsBackToPreviousBriefing() {
        Map<PaymentChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> expected =
                new LinkedHashMap<>();
        expected.put(PaymentChargeStatus.PENDING_CREATION,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(PaymentChargeStatus.AWAITING_PAYMENT,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(PaymentChargeStatus.PAID_REVIEW_REQUIRED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(PaymentChargeStatus.PAID_ON_SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(PaymentChargeStatus.CREATION_FAILED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);
        expected.put(PaymentChargeStatus.SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);

        for (Map.Entry<PaymentChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> entry
                : expected.entrySet()) {
            MemoryCharges charges = new MemoryCharges();
            charges.previousReleased = releasedCharge("old-hash");
            charges.current = newPurchaseChargeWithStatus(entry.getKey());
            var service = service(newPurchase(), charges, new MemoryJointCharges(),
                    BASE, new MemoryRetentions());

            var result = service.reissueRequestedLink(CONTACT,
                    "Pode reenviar o link do briefing da varanda?", NOW.plusSeconds(30));

            assertThat(result.outcome()).as("explicit status %s", entry.getKey())
                    .isEqualTo(entry.getValue());
            assertThat(result.linkOptional()).as("explicit status %s", entry.getKey()).isEmpty();
            assertThat(charges.saves).as("explicit status %s", entry.getKey()).isEmpty();
            assertThat(charges.previousReleased.briefingTokenHash()).isEqualTo("old-hash");
            assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
        }
    }

    @Test
    void explicitRequestForBlockedJointUnitDoesNotDeliverTheOtherUnit() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var retentions = new MemoryRetentions(retention(UNIT, BriefingRetention.DISPOSED));
        var service = service(newPurchase(), charges, joints, BASE, retentions);

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da sala?", NOW.plusSeconds(30));

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNAVAILABLE);
        assertThat(result.linkOptional()).isEmpty();
        assertThat(result.environmentLabel()).isEqualTo("sala");
        assertThat(joints.saves).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
    }

    @Test
    void allSingleChargeStatesAreClassifiedSafely() {
        Map<PaymentChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> expected =
                new LinkedHashMap<>();
        expected.put(PaymentChargeStatus.PENDING_CREATION,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(PaymentChargeStatus.AWAITING_PAYMENT,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(PaymentChargeStatus.PAID_REVIEW_REQUIRED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(PaymentChargeStatus.PAID_ON_SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(PaymentChargeStatus.CREATION_FAILED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);
        expected.put(PaymentChargeStatus.SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);
        expected.put(PaymentChargeStatus.RELEASED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);

        for (Map.Entry<PaymentChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> entry
                : expected.entrySet()) {
            MemoryCharges charges = new MemoryCharges();
            charges.current = singleChargeWithStatus(entry.getKey());
            var service = service(new MemoryConversations(conversation()), charges,
                    new MemoryJointCharges(), BASE, new MemoryRetentions());

            var result = service.reissueRequestedLink(CONTACT,
                    "Pode reenviar o link do briefing da sala?", NOW);

            assertThat(result.outcome()).as("single charge status %s", entry.getKey())
                    .isEqualTo(entry.getValue());
            if (entry.getKey() == PaymentChargeStatus.RELEASED) {
                assertThat(result.linkOptional()).isPresent();
                assertThat(charges.saves).hasSize(1);
            } else {
                assertThat(result.linkOptional()).isEmpty();
                assertThat(charges.saves).isEmpty();
                assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
            }
        }
    }

    @Test
    void allJointChargeStatesAreClassifiedSafely() {
        Map<JointChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> expected =
                new LinkedHashMap<>();
        expected.put(JointChargeStatus.PENDING_CREATION,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(JointChargeStatus.AWAITING_PAYMENT,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        expected.put(JointChargeStatus.REVIEW_REQUIRED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(JointChargeStatus.PAID_ON_SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_UNDER_REVIEW);
        expected.put(JointChargeStatus.CREATION_FAILED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);
        expected.put(JointChargeStatus.SUPERSEDED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.NOT_RELEASED);
        expected.put(JointChargeStatus.RELEASED,
                BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);

        for (Map.Entry<JointChargeStatus, BriefingLinkDeliveryService.ReissueResult.Outcome> entry
                : expected.entrySet()) {
            MemoryJointCharges joints = new MemoryJointCharges(jointChargeWithStatus(entry.getKey()));
            var service = service(new MemoryConversations(conversation()), new MemoryCharges(),
                    joints, BASE, new MemoryRetentions());

            var result = service.reissueRequestedLink(CONTACT,
                    "Pode reenviar o link do briefing da sala?", NOW);

            assertThat(result.outcome()).as("joint charge status %s", entry.getKey())
                    .isEqualTo(entry.getValue());
            if (entry.getKey() == JointChargeStatus.RELEASED) {
                assertThat(result.linkOptional()).isPresent();
                assertThat(joints.saves).hasSize(1);
            } else {
                assertThat(result.linkOptional()).isEmpty();
                assertThat(joints.saves).isEmpty();
                assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                        .briefingTokenHash()).isEqualTo("hash-sala");
            }
        }
    }

    @Test
    void genericRequestWithCurrentAndPreviousEligibleRequiresClarificationEvenIfCurrentReleased() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointSingle(
                "unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura", "hash-quarto"));
        var service = service(new MemoryConversations(conversation()), charges, joints,
                BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing?", NOW);

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(result.linkOptional()).isEmpty();
        assertThat(result.options()).containsExactlyInAnyOrder("sala", "quarto");
        assertThat(charges.saves).isEmpty();
        assertThat(joints.saves).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
    }

    @Test
    void genericRequestRefusesWhenCurrentBriefingIsRetainedEvenWithAnotherEligible() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointSingle(
                "unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura", "hash-quarto"));
        var service = service(new MemoryConversations(conversation()), charges, joints,
                BASE, new MemoryRetentions(retention(UNIT, BriefingRetention.DISPOSED)));

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing?", NOW);

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNAVAILABLE);
        assertThat(result.environmentLabel()).isEqualTo("sala");
        assertThat(result.linkOptional()).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(joints.saves).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
    }

    @Test
    void unknownExplicitBriefingTargetDoesNotFallBackToSingleReleasedUnit() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

        var unknownEnvironment = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da cozinha?", NOW);
        assertThat(unknownEnvironment.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(unknownEnvironment.linkOptional()).isEmpty();
        assertThat(unknownEnvironment.options()).containsExactly("sala");
        assertThat(service.reissueCurrentLink(CONTACT,
                "Pode reenviar o link do briefing da cozinha?", NOW)).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");

        var wrongService = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da sala do Decor Reforma?", NOW);
        assertThat(wrongService.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(wrongService.linkOptional()).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    @Test
    void genericRequestWithCommonContextStillReissuesSingleReleasedBriefing() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing para eu preencher, por favor?", NOW);

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(result.linkOptional()).isPresent();
        assertThat(charges.saves).hasSize(1);
        assertThat(charges.current.briefingTokenHash()).isNotEqualTo("old-hash");
    }

    @Test
    void numberedSalaRequestDoesNotFallBackToSala1Briefing() {
        ReceptionConversation sala1 = ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .bindContractingUnit(UNIT, "Sala 1", "environment-message", NOW);
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(new MemoryConversations(sala1), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

        var result = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da Sala 2?", NOW.plusSeconds(30));

        assertThat(result.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(result.linkOptional()).isEmpty();
        assertThat(result.environmentLabel()).isNull();
        assertThat(charges.saves).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    @Test
    void briefingReissueRejectsNumberedAndLetteredSuffixesMissingFromShortEnvironment() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

        for (String query : List.of("Pode reenviar o link do briefing da Sala 2?",
                "Pode reenviar o link do briefing da Sala A?")) {
            var result = service.reissueRequestedLink(CONTACT, query, NOW.plusSeconds(30));
            assertThat(result.outcome()).as(query)
                    .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
            assertThat(result.linkOptional()).as(query).isEmpty();
            assertThat(result.environmentLabel()).as(query).isNull();
            assertThat(charges.saves).as(query).isEmpty();
            assertThat(charges.current.briefingTokenHash()).as(query).isEqualTo("old-hash");
        }
    }

    @Test
    void briefingReissueSelectsExactCoexistingShortNumberedAndLetteredLabels() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointWithSuffixLabels());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        Map<String, String> queries = new LinkedHashMap<>();
        queries.put("Pode reenviar o link do briefing da Sala?", "unit-sala");
        queries.put("Pode reenviar o link do briefing da Sala 2?", "unit-sala-2");
        queries.put("Pode reenviar o link do briefing da Sala A?", "unit-sala-a");
        Map<String, String> hashes = new LinkedHashMap<>(Map.of(
                "unit-sala", "hash-sala",
                "unit-sala-2", "hash-sala-2",
                "unit-sala-a", "hash-sala-a"));
        for (Map.Entry<String, String> entry : queries.entrySet()) {
            String query = entry.getKey();
            String selected = entry.getValue();
            var result = service.reissueRequestedLink(CONTACT, query, NOW.plusSeconds(30));
            assertThat(result.outcome()).as(query)
                    .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
            assertThat(result.unitId()).as(query).isEqualTo(selected);
            String selectedToken = tokenOf(result.linkOptional().orElseThrow());
            Map<String, String> expectedHashes = new LinkedHashMap<>(hashes);
            expectedHashes.put(selected, hash(selectedToken));
            for (Map.Entry<String, String> hashEntry : expectedHashes.entrySet()) {
                assertThat(joints.current.itemByContractingUnitId(hashEntry.getKey()).orElseThrow()
                        .briefingTokenHash()).as(query + " " + hashEntry.getKey())
                        .isEqualTo(hashEntry.getValue());
                hashes.put(hashEntry.getKey(), hashEntry.getValue());
            }
        }
        int savesBeforeUnknown = joints.saves.size();
        Map<String, String> hashesBeforeUnknown = Map.of(
                "unit-sala", joints.current.itemByContractingUnitId("unit-sala").orElseThrow().briefingTokenHash(),
                "unit-sala-2", joints.current.itemByContractingUnitId("unit-sala-2").orElseThrow().briefingTokenHash(),
                "unit-sala-a", joints.current.itemByContractingUnitId("unit-sala-a").orElseThrow().briefingTokenHash());

        var unknown = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da Sala B?", NOW.plusSeconds(31));

        assertThat(unknown.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(unknown.linkOptional()).isEmpty();
        assertThat(joints.saves).hasSize(savesBeforeUnknown);
        assertThat(joints.current.itemByContractingUnitId("unit-sala").orElseThrow().briefingTokenHash())
                .isEqualTo(hashesBeforeUnknown.get("unit-sala"));
        assertThat(joints.current.itemByContractingUnitId("unit-sala-2").orElseThrow().briefingTokenHash())
                .isEqualTo(hashesBeforeUnknown.get("unit-sala-2"));
        assertThat(joints.current.itemByContractingUnitId("unit-sala-a").orElseThrow().briefingTokenHash())
                .isEqualTo(hashesBeforeUnknown.get("unit-sala-a"));
    }

    @Test
    void twoSalasWithDifferentServicesAreDisambiguatedByEnvironmentAndService() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(jointChargeWithTwoSalas());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var ambiguous = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da sala?", NOW.plusSeconds(30));
        assertThat(ambiguous.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(ambiguous.linkOptional()).isEmpty();
        assertThat(ambiguous.options()).containsExactlyInAnyOrder(
                "sala (Decor Interiores)", "sala (Decor Pintura)");
        assertThat(joints.saves).isEmpty();
        assertThat(charges.saves).isEmpty();
        assertThat(joints.current.itemByContractingUnitId("unit-sala-interiores").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala-interiores");
        assertThat(joints.current.itemByContractingUnitId("unit-sala-pintura").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala-pintura");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");

        var selected = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da sala do Decor Pintura?", NOW.plusSeconds(30));
        assertThat(selected.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(selected.unitId()).isEqualTo("unit-sala-pintura");
        assertThat(selected.environmentLabel()).isEqualTo("sala");
        String selectedToken = tokenOf(selected.linkOptional().orElseThrow());
        assertThat(joints.current.itemByContractingUnitId("unit-sala-pintura").orElseThrow()
                .briefingTokenHash()).isEqualTo(hash(selectedToken));
        assertThat(joints.current.itemByContractingUnitId("unit-sala-interiores").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala-interiores");
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");

        var other = service.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da sala do Decor Interiores?", NOW.plusSeconds(31));
        assertThat(other.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(other.unitId()).isEqualTo("unit-sala-interiores");
        String otherToken = tokenOf(other.linkOptional().orElseThrow());
        assertThat(joints.current.itemByContractingUnitId("unit-sala-interiores").orElseThrow()
                .briefingTokenHash()).isEqualTo(hash(otherToken));
        assertThat(joints.current.itemByContractingUnitId("unit-sala-pintura").orElseThrow()
                .briefingTokenHash()).isEqualTo(hash(selectedToken));
        assertThat(charges.current.briefingTokenHash()).isEqualTo("new-hash");
    }

    @Test
    void fichaVocabularyResolvesSingleEligibleBriefingWithoutChangingSelection() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        var service = service(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions());

        var generic = service.reissueRequestedLink(CONTACT,
                "reenvie o link da ficha", NOW);
        assertThat(generic.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(generic.unitId()).isEqualTo(UNIT);
        assertThat(generic.environmentLabel()).isEqualTo("sala");
        assertThat(generic.linkOptional()).isPresent();

        var byEnvironment = service.reissueRequestedLink(CONTACT,
                "link da ficha da sala", NOW.plusSeconds(1));
        assertThat(byEnvironment.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(byEnvironment.unitId()).isEqualTo(UNIT);
        assertThat(byEnvironment.environmentLabel()).isEqualTo("sala");
        assertThat(byEnvironment.linkOptional()).isPresent();
    }

    @Test
    void fichaVocabularyWithTwoEligibleBriefingsRequiresClarificationAndPreservesUnknownProtection() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointCharge());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var ambiguous = service.reissueRequestedLink(CONTACT,
                "link da ficha", NOW.plusSeconds(30));
        assertThat(ambiguous.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(ambiguous.linkOptional()).isEmpty();
        assertThat(ambiguous.options()).containsExactlyInAnyOrder("sala", "quarto");
        assertThat(ambiguous.pendingOptions()).containsExactly("varanda");
        assertThat(joints.saves).isEmpty();
        assertThat(charges.saves).isEmpty();

        var selected = service.reissueRequestedLink(CONTACT,
                "reenvie o link da ficha do quarto", NOW.plusSeconds(31));
        assertThat(selected.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(selected.unitId()).isEqualTo("unit-quarto");
        assertThat(selected.environmentLabel()).isEqualTo("quarto");
        String token = tokenOf(selected.linkOptional().orElseThrow());
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo(hash(token));
        assertThat(joints.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        int savesBeforeUnknown = joints.saves.size();
        String hashBeforeUnknown = joints.current.itemByContractingUnitId("unit-quarto")
                .orElseThrow().briefingTokenHash();

        var unknown = service.reissueRequestedLink(CONTACT,
                "link da ficha da cozinha", NOW.plusSeconds(32));
        assertThat(unknown.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(unknown.linkOptional()).isEmpty();
        assertThat(unknown.options()).containsExactlyInAnyOrder("sala", "quarto");
        assertThat(joints.saves).hasSize(savesBeforeUnknown);
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo(hashBeforeUnknown);
    }

    @Test
    void fichaVocabularyKeepsServiceAndEnvironmentSelectionForRepeatedSalas() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingNewPurchaseCharge();
        MemoryJointCharges joints = new MemoryJointCharges(jointChargeWithTwoSalas());
        var service = service(newPurchase(), charges, joints, BASE, new MemoryRetentions());

        var ambiguous = service.reissueRequestedLink(CONTACT,
                "link da ficha da sala", NOW.plusSeconds(30));
        assertThat(ambiguous.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(ambiguous.options()).containsExactlyInAnyOrder(
                "sala (Decor Interiores)", "sala (Decor Pintura)");
        assertThat(ambiguous.linkOptional()).isEmpty();

        var selected = service.reissueRequestedLink(CONTACT,
                "link da ficha da sala do Decor Pintura", NOW.plusSeconds(31));
        assertThat(selected.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(selected.unitId()).isEqualTo("unit-sala-pintura");
        assertThat(joints.current.itemByContractingUnitId("unit-sala-interiores").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala-interiores");

        var unknown = service.reissueRequestedLink(CONTACT,
                "link da ficha da sala do Decor Reforma", NOW.plusSeconds(32));
        assertThat(unknown.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.UNKNOWN_UNIT);
        assertThat(unknown.linkOptional()).isEmpty();
        assertThat(unknown.options()).containsExactlyInAnyOrder(
                "sala (Decor Interiores)", "sala (Decor Pintura)");
    }

    private static MemoryConversations newPurchase() {
        return new MemoryConversations(ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .bindContractingUnit("unit-new", "varanda", "new-message", NOW.plusSeconds(20)));
    }

    @ParameterizedTest
    @ValueSource(strings = {BriefingRetention.DISPOSING, BriefingRetention.DISPOSED})
    void refusesToReissueASingleUnitWhileDispositionBlocksContent(String status) {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        MemoryVault vault = new MemoryVault();
        BriefingLinkDeliveryService service = service(conversations, charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions(retention(UNIT, status)));
        service.setBriefingLocatorVault(vault);

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(charges.saves).isEmpty();
        assertThat(vault.values).isEmpty();
    }

    @Test
    void refusesToReissueAJointUnitWhileDispositionBlocksThatUnit() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        MemoryJointCharges jointCharges = new MemoryJointCharges(releasedJointCharge());
        BriefingLinkDeliveryService service = service(conversations, charges,
                jointCharges, BASE, new MemoryRetentions(retention(UNIT, BriefingRetention.DISPOSING)));

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(jointCharges.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(jointCharges.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
        assertThat(jointCharges.saves).isEmpty();
    }

    @Test
    void restoresTheHashAndErasesTheNewLocatorWhenDispositionStartsDuringReissue() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        MemoryRetentions retentions = new MemoryRetentions()
                .then(Optional.empty())
                .then(Optional.of(retention(UNIT, BriefingRetention.DISPOSING)));
        MemoryVault vault = new MemoryVault();
        BriefingLinkDeliveryService service = service(conversations, charges,
                new MemoryJointCharges(), BASE, retentions);
        service.setBriefingLocatorVault(vault);

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(charges.saves).hasSize(2);
        assertThat(vault.values).isEmpty();
        assertThat(vault.erased).contains(UNIT);
    }

    @Test
    void restoresTheJointHashAndErasesTheNewLocatorWhenDispositionStartsDuringReissue() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        MemoryJointCharges jointCharges = new MemoryJointCharges(releasedJointCharge());
        MemoryRetentions retentions = new MemoryRetentions()
                .then(Optional.empty())
                .then(Optional.of(retention(UNIT, BriefingRetention.DISPOSING)));
        MemoryVault vault = new MemoryVault();
        BriefingLinkDeliveryService service = service(conversations, charges,
                jointCharges, BASE, retentions);
        service.setBriefingLocatorVault(vault);

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(jointCharges.current.itemByContractingUnitId(UNIT).orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-sala");
        assertThat(jointCharges.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo("hash-quarto");
        assertThat(jointCharges.saves).hasSize(2);
        assertThat(vault.values).isEmpty();
        assertThat(vault.erased).contains(UNIT);
    }

    @Test
    void erasesAnExistingLocatorAndDoesNotReturnItWhenDispositionStartsAfterResolution() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        MemoryRetentions retentions = new MemoryRetentions()
                .then(Optional.empty())
                .then(Optional.of(retention(UNIT, BriefingRetention.DISPOSING)));
        MemoryVault vault = new MemoryVault();
        vault.record("charge-1", UNIT, BASE + "/briefing/existing", NOW.minusSeconds(5));
        BriefingLinkDeliveryService service = service(conversations, charges,
                new MemoryJointCharges(), BASE, retentions);
        service.setBriefingLocatorVault(vault);

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(charges.saves).isEmpty();
        assertThat(vault.values).isEmpty();
        assertThat(vault.erased).contains(UNIT);
    }

    @Test
    void failsClosedWhenTheDispositionAuthorityIsUnavailable() {
        MemoryConversations conversations = new MemoryConversations(conversation());
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(
                conversations, charges, new MemoryJointCharges(), properties(BASE));

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
        assertThat(charges.saves).isEmpty();
    }

    @Test
    void refusesToReissueBeforeReleaseWithoutTouchingTheHash() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = pendingCharge();
        BriefingLinkDeliveryService service = service(
                new MemoryConversations(conversation()), charges, new MemoryJointCharges(),
                BASE, new MemoryRetentions());

        assertThat(service.reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    @Test
    void refusesToGuessWithoutAConversationOrAValidPublicBase() {
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge("old-hash");
        assertThat(service(new MemoryConversations(null), charges,
                new MemoryJointCharges(), BASE, new MemoryRetentions())
                .reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(service(new MemoryConversations(conversation()), charges,
                new MemoryJointCharges(), "not-a-url", new MemoryRetentions())
                .reissueCurrentLink(CONTACT, NOW)).isEmpty();
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    private static BriefingLinkDeliveryService service(MemoryConversations conversations,
                                                       PaymentChargeGateway charges,
                                                       JointChargeGateway jointCharges,
                                                       String baseUrl,
                                                       BriefingRetentionGateway retentions) {
        BriefingLinkDeliveryService service = new BriefingLinkDeliveryService(
                conversations, charges, jointCharges, properties(baseUrl));
        service.setBriefingRetentionGateway(retentions);
        return service;
    }

    private static BriefingRetention retention(String unitId, String status) {
        BriefingRetention.Disposal disposal = BriefingRetention.DISPOSED.equals(status)
                ? BriefingRetention.Disposal.started("ops", NOW, "support ended")
                        .disposed("ops", NOW.plusSeconds(1), 0, 0)
                : BriefingRetention.Disposal.started("ops", NOW, "support ended");
        return new BriefingRetention("retention:" + unitId, "briefing-1", "charge-1", unitId,
                status, BriefingRetention.BASIS_NONE, null, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Hold.none(),
                disposal, NOW, NOW.plusSeconds(1), 1);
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

    private static JointCharge releasedJointSingle(String unitId, String environment,
                                                   String serviceType, String serviceName,
                                                   String hash) {
        return JointCharge.pendingCreation("joint-" + unitId, CONTACT, "conversation-1",
                        List.of(draft(unitId, environment, serviceType, serviceName)),
                        Map.of(unitId, hash), "joint-idem-" + unitId, NOW)
                .activate(new AsaasPixCharge("pay-" + unitId, "PENDING",
                        "https://sandbox.asaas.com/i/pay-" + unitId, "PIX", null, null),
                        NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));
    }

    private static JointCharge releasedJointWithSuffixLabels() {
        List<JointChargeItemDraft> drafts = List.of(
                draft("unit-sala", "Sala", "DECOR_INTERIORES", "Decor Interiores"),
                draft("unit-sala-2", "Sala 2", "DECOR_INTERIORES", "Decor Interiores"),
                draft("unit-sala-a", "Sala A", "DECOR_INTERIORES", "Decor Interiores"));
        Map<String, String> hashes = Map.of(
                "unit-sala", "hash-sala",
                "unit-sala-2", "hash-sala-2",
                "unit-sala-a", "hash-sala-a");
        return JointCharge.pendingCreation("joint-suffix-labels", CONTACT, "conversation-1",
                        drafts, hashes, "joint-suffix-labels-idem", NOW)
                .activate(new AsaasPixCharge("pay-joint-suffix-labels", "PENDING",
                        "https://sandbox.asaas.com/i/pay-joint-suffix-labels", "PIX", null, null),
                        NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));
    }

    private static JointCharge jointChargeWithTwoSalas() {
        return JointCharge.pendingCreation("joint-salas", CONTACT, "conversation-1",
                        List.of(draft("unit-sala-interiores", "sala", "DECOR_INTERIORES",
                                        "Decor Interiores"),
                                draft("unit-sala-pintura", "sala", "DECOR_PINTURA",
                                        "Decor Pintura")),
                        Map.of("unit-sala-interiores", "hash-sala-interiores",
                                "unit-sala-pintura", "hash-sala-pintura"),
                        "joint-salas-idem", NOW)
                .activate(new AsaasPixCharge("pay-joint-salas", "PENDING",
                        "https://sandbox.asaas.com/i/pay-joint-salas", "PIX", null, null),
                        NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));
    }

    private static JointChargeItemDraft draft(String unitId, String environment, String serviceType) {
        return draft(unitId, environment, serviceType, serviceType);
    }

    private static JointChargeItemDraft draft(String unitId, String environment,
                                               String serviceType, String serviceName) {
        return new JointChargeItemDraft(unitId, "conversation-1", serviceType, serviceName,
                environment, "environment-message-" + unitId, "terms-" + unitId,
                "https://fixtures.urbana.local/terms/" + serviceType.toLowerCase(),
                "v1", "acceptance-message-" + unitId, "acceptance-event-" + unitId,
                "Aceito os termos", NOW.minusSeconds(10), new BigDecimal("400.00"));
    }

    private static PaymentCharge pendingNewPurchaseBase() {
        return PaymentCharge.pendingCreation("charge-new", "conversation-1", CONTACT,
                "unit-new", "DECOR_INTERIORES", "terms-new",
                "https://fixtures.urbana.local/terms", new BigDecimal("400.00"),
                "new-hash", "idem-new", NOW.plusSeconds(20));
    }

    private static PaymentCharge pendingNewPurchaseCharge() {
        return pendingNewPurchaseBase().activate(new AsaasPixCharge("pay-new", "PENDING",
                "https://sandbox.asaas.com/i/pay-new", "PIX", null, null), NOW.plusSeconds(21));
    }

    private static PaymentCharge newPurchaseChargeWithStatus(PaymentChargeStatus status) {
        PaymentCharge base = pendingNewPurchaseBase();
        AsaasPixCharge provider = new AsaasPixCharge("pay-new", "PENDING",
                "https://sandbox.asaas.com/i/pay-new", "PIX", null, null);
        return switch (status) {
            case PENDING_CREATION -> base;
            case AWAITING_PAYMENT -> base.activate(provider, NOW.plusSeconds(21));
            case CREATION_FAILED -> base.failCreation("PROVIDER_CREATION_FAILED", NOW.plusSeconds(21));
            case SUPERSEDED -> base.supersede("next-charge", NOW.plusSeconds(21));
            case PAID_ON_SUPERSEDED -> base.supersede("next-charge", NOW.plusSeconds(21))
                    .markPaidOnSuperseded("RECEIVED", NOW.plusSeconds(22));
            case PAID_REVIEW_REQUIRED -> base.markReview("REVIEW", "RECEIVED", NOW.plusSeconds(21));
            case RELEASED -> base.activate(provider, NOW.plusSeconds(21))
                    .release("RECEIVED", NOW.plusSeconds(22));
        };
    }

    private static PaymentCharge singleChargeWithStatus(PaymentChargeStatus status) {
        PaymentCharge base = pendingCharge();
        AsaasPixCharge provider = new AsaasPixCharge("pay-1", "PENDING",
                "https://sandbox.asaas.com/i/pay-1", "PIX", null, null);
        return switch (status) {
            case PENDING_CREATION -> base;
            case AWAITING_PAYMENT -> base.activate(provider, NOW);
            case RELEASED -> base.activate(provider, NOW).release("RECEIVED", NOW.plusSeconds(1));
            case CREATION_FAILED -> base.failCreation("PROVIDER_CREATION_FAILED", NOW);
            case SUPERSEDED -> base.supersede("next-charge", NOW);
            case PAID_ON_SUPERSEDED -> base.supersede("next-charge", NOW)
                    .markPaidOnSuperseded("RECEIVED", NOW);
            case PAID_REVIEW_REQUIRED -> base.markReview("REVIEW", "RECEIVED", NOW);
        };
    }

    private static JointCharge jointChargeWithStatus(JointChargeStatus status) {
        JointCharge base = JointCharge.pendingCreation("joint-1", CONTACT, "conversation-1",
                List.of(draft(UNIT, "sala", "DECOR_INTERIORES")),
                Map.of(UNIT, "hash-sala"), "joint-idem", NOW);
        AsaasPixCharge provider = new AsaasPixCharge("pay-joint", "PENDING",
                "https://sandbox.asaas.com/i/pay-joint", "PIX", null, null);
        return switch (status) {
            case PENDING_CREATION -> base;
            case AWAITING_PAYMENT -> base.activate(provider, NOW.plusSeconds(1));
            case RELEASED -> base.activate(provider, NOW.plusSeconds(1))
                    .makeCurrent(NOW.plusSeconds(2)).release(NOW.plusSeconds(3));
            case CREATION_FAILED -> base.failCreation("PROVIDER_CREATION_FAILED", NOW.plusSeconds(1));
            case SUPERSEDED -> base.supersede("next-joint", NOW.plusSeconds(1));
            case REVIEW_REQUIRED -> base.activate(provider, NOW.plusSeconds(1))
                    .makeCurrent(NOW.plusSeconds(2))
                    .markReview("REVIEW", "RECEIVED", NOW.plusSeconds(3));
            case PAID_ON_SUPERSEDED -> base.supersede("next-joint", NOW.plusSeconds(1))
                    .markPaidOnSuperseded(new BigDecimal("400.00"), "RECEIVED", NOW.plusSeconds(2));
        };
    }

    private static String tokenOf(String url) {
        return URI.create(url).getPath().substring("/briefing/".length());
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

    private static final class MemoryRetentions implements BriefingRetentionGateway {
        private final List<Optional<BriefingRetention>> sequence = new ArrayList<>();
        private Optional<BriefingRetention> value = Optional.empty();

        private MemoryRetentions() {
        }

        private MemoryRetentions(BriefingRetention value) {
            this.value = Optional.of(value);
        }

        private MemoryRetentions then(Optional<BriefingRetention> next) {
            sequence.add(next);
            return this;
        }

        @Override
        public Optional<BriefingRetention> findById(String id) {
            return value;
        }

        @Override
        public Optional<BriefingRetention> findByBriefingId(String briefingId) {
            return value;
        }

        @Override
        public Optional<BriefingRetention> findByContractingUnitId(String contractingUnitId) {
            return sequence.isEmpty() ? value.filter(entry -> entry.contractingUnitId().equals(contractingUnitId))
                    : sequence.remove(0);
        }

        @Override
        public List<BriefingRetention> findAll() {
            return value.map(List::of).orElse(List.of());
        }

        @Override
        public BriefingRetention create(BriefingRetention retention) {
            value = Optional.of(retention);
            return retention;
        }

        @Override
        public Optional<BriefingRetention> update(BriefingRetention retention, long expectedVersion) {
            value = Optional.of(retention);
            return value;
        }
    }

    private static final class MemoryVault implements BriefingLocatorVault {
        private final java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        private final List<String> erased = new ArrayList<>();

        @Override
        public void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
            values.put(chargeId + ":" + contractingUnitId, briefingUrl);
        }

        @Override
        public void replace(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
            record(chargeId, contractingUnitId, briefingUrl, now);
        }

        @Override
        public Optional<String> resolve(String chargeId, String contractingUnitId) {
            return Optional.ofNullable(values.get(chargeId + ":" + contractingUnitId));
        }

        @Override
        public void erase(String chargeId, String contractingUnitId) {
            values.remove(chargeId + ":" + contractingUnitId);
            erased.add(contractingUnitId);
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
        private PaymentCharge previousReleased;
        private PaymentCharge current;
        private final List<String> hashes = new ArrayList<>();
        private final List<PaymentCharge> saves = new ArrayList<>();

        @Override
        public Optional<PaymentCharge> findById(String id) {
            if (current != null && current.id().equals(id)) {
                return Optional.of(current);
            }
            return previousReleased != null && previousReleased.id().equals(id)
                    ? Optional.of(previousReleased) : Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findByIdempotencyKey(String idempotencyKey) {
            return Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findCurrentByContractingUnitId(String contractingUnitId) {
            if (current != null && current.contractingUnitId().equals(contractingUnitId)) {
                return Optional.of(current);
            }
            return previousReleased != null && previousReleased.contractingUnitId().equals(contractingUnitId)
                    ? Optional.of(previousReleased) : Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findByProviderChargeId(String providerChargeId) {
            return Optional.empty();
        }

        @Override
        public Optional<PaymentCharge> findByBriefingTokenHash(String briefingTokenHash) {
            if (current != null && current.briefingTokenHash().equals(briefingTokenHash)) {
                return Optional.of(current);
            }
            return previousReleased != null && previousReleased.briefingTokenHash().equals(briefingTokenHash)
                    ? Optional.of(previousReleased) : Optional.empty();
        }

        @Override
        public List<PaymentCharge> findByConversationId(String conversationId) {
            List<PaymentCharge> values = new ArrayList<>();
            if (previousReleased != null) {
                values.add(previousReleased);
            }
            if (current != null) {
                values.add(current);
            }
            return values;
        }

        @Override
        public PaymentCharge create(PaymentCharge charge) {
            current = charge;
            return charge;
        }

        @Override
        public PaymentCharge save(PaymentCharge charge) {
            if (previousReleased != null && previousReleased.id().equals(charge.id())) {
                previousReleased = charge;
            } else {
                current = charge;
            }
            hashes.add(charge.briefingTokenHash());
            saves.add(charge);
            return charge;
        }

        @Override
        public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            return false;
        }
    }

    private static final class MemoryJointCharges implements JointChargeGateway {
        private JointCharge current;
        private final List<JointCharge> saves = new ArrayList<>();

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
        @Override public JointCharge save(JointCharge charge) {
            current = charge;
            saves.add(charge);
            return charge;
        }
        @Override public boolean markReleased(String chargeId, String providerStatus, Instant now) { return false; }
    }
}
