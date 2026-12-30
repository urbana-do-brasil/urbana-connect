package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryMode;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class OperationalNoticeServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final String CONTACT = "poc:ana";
    private static final String UNIT = "unit-sala";
    private static final String CHARGE = "charge-1";
    private static final String BRIEFING_URL = "https://briefing.urbana.test/briefing/opaque-token";

    private NoticeTestSupport.InMemoryNoticeGateway notices;
    private NoticeTestSupport.InMemoryPreferenceGateway preferences;
    private NoticeTestSupport.InMemoryConversations conversations;
    private NoticeTestSupport.InMemoryTranscript transcript;
    private NoticeTestSupport.InMemoryAddresses addresses;
    private NoticeTestSupport.InMemoryLocatorVault locators;
    private NoticeTestSupport.RecordingTransport transport;
    private NoticeTestSupport.MutableClock clock;
    private NoticeTestSupport.MutableFunds funds;
    private NoticeProperties properties;
    private ReceptionTurnCoordinator coordinator;
    private OperationalNoticeService service;

    @BeforeEach
    void setUp() {
        notices = new NoticeTestSupport.InMemoryNoticeGateway();
        preferences = new NoticeTestSupport.InMemoryPreferenceGateway();
        conversations = new NoticeTestSupport.InMemoryConversations();
        transcript = new NoticeTestSupport.InMemoryTranscript();
        addresses = new NoticeTestSupport.InMemoryAddresses();
        locators = new NoticeTestSupport.InMemoryLocatorVault();
        transport = new NoticeTestSupport.RecordingTransport();
        clock = new NoticeTestSupport.MutableClock(NOW);
        funds = new NoticeTestSupport.MutableFunds();
        properties = enabledProperties();
        coordinator = new ReceptionTurnCoordinator();
        conversations.put(conversation());
        addresses.remember(CONTACT, "5511999999999");
        locators.record(CHARGE, UNIT, BRIEFING_URL, NOW);
        service = service(properties);
    }

    @Test
    void paymentNoticeSendsFreeTextWithTheAuthorizedUnitLocator() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));

        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.sent()).isTrue();
        assertThat(transport.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.PAYMENT_APPROVED);
            assertThat(outbound.deliveryMode()).isEqualTo(NoticeDeliveryMode.FREE_TEXT);
            assertThat(outbound.phoneNumber()).isEqualTo("5511999999999");
            assertThat(outbound.body()).contains("Decor Interiores", "Sala", BRIEFING_URL);
            assertThat(outbound.body()).doesNotContain("medida", "foto", "notas privadas");
        });
        assertThat(notices.findById(notice.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.SENT);
    }

    @Test
    void silenceOrAnOfferWithoutAChoiceNeverSends() {
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.paymentApproved(charge());
        new NoticePreferenceService(preferences, conversations)
                .offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);

        int result = service.dispatchPending();

        assertThat(result).isZero();
        assertThat(transport.sent).isEmpty();
        assertThat(notices.findPending()).singleElement()
                .satisfies(notice -> assertThat(notice.blockedReason())
                        .isEqualTo(OperationalNoticeService.WAITING_CONSENT));
    }

    @Test
    void withdrawalCancelsAQueuedNoticeBeforeTransport() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        new NoticePreferenceService(preferences, conversations).recordChoice(CONTACT, UNIT,
                NoticePreferenceStatus.WITHDRAWN, "message-no", "event-no", "AVISOS NÃO",
                NOW.plusSeconds(1));
        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.sent()).isFalse();
        assertThat(result.reason()).isEqualTo(OperationalNoticeService.CONSENT_WITHDRAWN);
        assertThat(transport.sent).isEmpty();
        assertThat(notices.findById(notice.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.CANCELLED);
    }

    @Test
    void aClosedWindowWaitsForInboundAndThenUsesFreeText() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofHours(25)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        assertThat(service.dispatch(notice.id()).reason())
                .isEqualTo(OperationalNoticeService.WAITING_WINDOW);
        assertThat(transport.sent).isEmpty();

        inboundAt(NOW.minus(Duration.ofSeconds(10)));
        NoticeDispatchResult opened = service.dispatch(notice.id());

        assertThat(opened.sent()).isTrue();
        assertThat(transport.sent).singleElement()
                .satisfies(outbound -> assertThat(outbound.deliveryMode())
                        .isEqualTo(NoticeDeliveryMode.FREE_TEXT));
    }

    @Test
    void aClosedWindowNeverUsesAnIncompleteOrUnverifiedTemplate() {
        properties.setBilledTemplateSendEnabled(true);
        properties.getPaymentApproved().setName("fixture_payment_approved");
        properties.getPaymentApproved().setApproved(true);
        properties.getPaymentApproved().setCostVerified(false);
        properties.getPaymentApproved().setVerifiedCost(new BigDecimal("0.02"));
        grantConsent();
        inboundAt(NOW.minus(Duration.ofHours(25)));

        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        assertThat(service.dispatch(notice.id()).reason())
                .isEqualTo(OperationalNoticeService.WAITING_WINDOW);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void aClosedWindowUsesOnlyTheLocallyApprovedCostVerifiedTemplate() {
        properties.setBilledTemplateSendEnabled(true);
        properties.getPaymentApproved().setName("fixture_payment_approved");
        properties.getPaymentApproved().setApproved(true);
        properties.getPaymentApproved().setCostVerified(true);
        properties.getPaymentApproved().setVerifiedCost(new BigDecimal("0.02"));
        grantConsent();
        inboundAt(NOW.minus(Duration.ofHours(25)));

        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.sent()).isTrue();
        assertThat(transport.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.deliveryMode()).isEqualTo(NoticeDeliveryMode.TEMPLATE);
            assertThat(outbound.templateName()).isEqualTo("fixture_payment_approved");
            assertThat(outbound.templateLanguage()).isEqualTo("pt_BR");
            assertThat(outbound.templateParameters()).contains(BRIEFING_URL);
        });
    }

    @Test
    void disposedUnitIsCancelledBeforeTheEncryptedLocatorIsDecrypted() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.setEligibilityGate(notice -> Optional.of(OperationalNoticeService.BRIEFING_DISPOSED));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.BRIEFING_DISPOSED);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(locators.resolves).isZero();
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void disposingUnitIsCancelledBeforeTheEncryptedLocatorIsDecrypted() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.setEligibilityGate(notice -> Optional.of(OperationalNoticeService.BRIEFING_DISPOSING));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        assertThat(service.dispatch(notice.id()).reason())
                .isEqualTo(OperationalNoticeService.BRIEFING_DISPOSING);
        assertThat(locators.resolves).isZero();
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void staleCorrectionIsCancelledWithoutSending() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.setEligibilityGate(notice -> Optional.of(
                OperationalNoticeService.STALE_CORRECTION_REVISION));
        OperationalNotice notice = OperationalNotice.correctionRequested("briefing-1", 1, CHARGE,
                UNIT, "conv", CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala", NOW);
        notices.insertIfAbsent(notice);

        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.STALE_CORRECTION_REVISION);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void approvedBriefingSendsTheBookingLinkAfterOptOut() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        new NoticePreferenceService(preferences, conversations).recordChoice(CONTACT, UNIT,
                NoticePreferenceStatus.WITHDRAWN, "message-no", "event-no", "AVISOS NÃO",
                NOW.plusSeconds(1));
        String bookingUrl = "https://calendar.app.google/test-booking";
        OperationalNotice notice = OperationalNotice.briefingApproved("handoff-1", "briefing-1",
                2, CHARGE, UNIT, "conv", CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala",
                bookingUrl, NOW);
        notices.insertIfAbsent(notice);

        assertThat(service.dispatch(notice.id()).sent()).isTrue();
        service.dispatch(notice.id());

        assertThat(transport.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.BRIEFING_APPROVED);
            assertThat(outbound.body()).contains(bookingUrl);
        });
    }

    @Test
    void approvalCancelledByTheOldConsentRuleIsRearmedOnceAndSendsWithoutConsent() {
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        new NoticePreferenceService(preferences, conversations).offer(CONTACT, UNIT, "conv",
                "terms-1", "outbound-terms", NOW);
        new NoticePreferenceService(preferences, conversations).recordChoice(CONTACT, UNIT,
                NoticePreferenceStatus.WITHDRAWN, "message-no", "event-no", "AVISOS NÃO", NOW.plusSeconds(1));
        String bookingUrl = "https://calendar.app.google/test-booking";
        OperationalNotice pending = notices.insertIfAbsent(OperationalNotice.briefingApproved("handoff-1",
                "briefing-1", 2, CHARGE, UNIT, "conv", CONTACT, "DECOR_INTERIORES",
                "Decor Interiores", "Sala", bookingUrl, NOW)).notice();
        notices.cancel(pending.id(), pending.version(), OperationalNoticeService.CONSENT_WITHDRAWN,
                NOW.plusSeconds(1));
        UnitSchedulingHandoff handoff = UnitSchedulingHandoff.queued("handoff-1", "briefing-1", 2,
                CHARGE, UNIT, "conv", CONTACT, "arch-demo", "DECOR_INTERIORES",
                "Decor Interiores", "Sala", bookingUrl, NOW);

        OperationalNotice rearmed = service.briefingApproved(handoff).orElseThrow();
        assertThat(rearmed.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(service.dispatch(rearmed.id()).sent()).isTrue();
        assertThat(transport.sent).singleElement().satisfies(outbound ->
                assertThat(outbound.body()).contains(bookingUrl));
        assertThat(notices.findById(rearmed.id()).orElseThrow().status()).isEqualTo(NoticeStatus.SENT);
    }

    @Test
    void staleApprovalIsCancelledBeforeUsingTheBookingUrl() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.setEligibilityGate(notice -> Optional.of(
                OperationalNoticeService.STALE_BRIEFING_APPROVAL));
        OperationalNotice notice = OperationalNotice.briefingApproved("handoff-1", "briefing-1",
                2, CHARGE, UNIT, "conv", CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala",
                "https://calendar.app.google/stale-booking", NOW);
        notices.insertIfAbsent(notice);

        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.STALE_BRIEFING_APPROVAL);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void unavailableEligibilityCheckWaitsWithoutDecryptingOrSending() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        service.setEligibilityGate(notice -> Optional.of(
                OperationalNoticeService.ELIGIBILITY_CHECK_UNAVAILABLE));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.ELIGIBILITY_CHECK_UNAVAILABLE);
        assertThat(result.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(locators.resolves).isZero();
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void unsupportedOwnershipTopologyFailsClosed() {
        properties.setOwnershipTopology("clustered");
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        NoticeDispatchResult result = service.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.OWNERSHIP_TOPOLOGY_UNSUPPORTED);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void missingOwnershipCoordinatorFailsClosed() {
        OperationalNoticeService uncoordinated = new OperationalNoticeService(notices, preferences,
                conversations, transcript, addresses, locators, transport,
                new NoticeTemplateCatalog(properties), new CommercialPolicyService(), properties,
                () -> !funds.exhausted, clock);
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = uncoordinated.paymentApproved(charge()).orElseThrow();

        NoticeDispatchResult result = uncoordinated.dispatch(notice.id());

        assertThat(result.reason())
                .isEqualTo(OperationalNoticeService.OWNERSHIP_COORDINATOR_UNAVAILABLE);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void humanTakeoverUnderTheSharedContactLockWinsBeforeDispatch() throws Exception {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);

        Future<NoticeDispatchResult> dispatched;
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Thread takeover = new Thread(() -> coordinator.serialize(CONTACT, () -> {
                lockHeld.countDown();
                try {
                    releaseLock.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                conversations.put(conversation().requestHumanHandoff("tomou a conversa", NOW));
                return null;
            }));
            takeover.start();
            assertThat(lockHeld.await(5, TimeUnit.SECONDS)).isTrue();
            dispatched = pool.submit(() -> service.dispatch(notice.id()));
            Thread.sleep(100);
            assertThat(dispatched.isDone()).isFalse();
            releaseLock.countDown();
            takeover.join(5000);
            NoticeDispatchResult result = dispatched.get(5, TimeUnit.SECONDS);
            assertThat(result.reason()).isEqualTo(OperationalNoticeService.WAITING_HUMAN);
            assertThat(transport.sent).isEmpty();
        }
    }

    @Test
    void humanOwnershipSuppressesEvenWithoutAnyAiGeneratedText() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        conversations.put(conversation().requestHumanHandoff("cliente pediu a arquiteta",
                NOW.minus(Duration.ofMinutes(1))));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        assertThat(service.dispatch(notice.id()).reason())
                .isEqualTo(OperationalNoticeService.WAITING_HUMAN);
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void humanTakeoverBetweenTheFirstGateAndTheSendAbandonsTheClaim() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        ReceptionConversation ai = conversations.findByContactId(CONTACT).orElseThrow();
        ReceptionConversation human = ai.requestHumanHandoff("tomou a conversa",
                NOW.minus(Duration.ofSeconds(1)));
        TakeoverConversations takeover = new TakeoverConversations(ai, human);
        OperationalNoticeService guarded = new OperationalNoticeService(notices, preferences,
                takeover, transcript, addresses, locators, transport,
                new NoticeTemplateCatalog(properties), new CommercialPolicyService(), properties,
                () -> !funds.exhausted, clock);
        guarded.setOwnershipCoordinator(coordinator);
        OperationalNotice notice = notices.insertIfAbsent(OperationalNotice.paymentApproved(
                CHARGE, UNIT, "conv", CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala",
                NOW)).notice();

        NoticeDispatchResult result = guarded.dispatch(notice.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.WAITING_HUMAN);
        assertThat(transport.sent).isEmpty();
        OperationalNotice current = notices.findById(notice.id()).orElseThrow();
        assertThat(current.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(current.blockedReason()).isEqualTo(OperationalNoticeService.WAITING_HUMAN);
    }

    @Test
    void exhaustedFundsSuppressDeliveryAndNeverCreateAFundsNotice() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        funds.exhausted = true;
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();

        assertThat(service.dispatch(notice.id()).reason())
                .isEqualTo(OperationalNoticeService.WAITING_FUNDS);
        assertThat(transport.sent).isEmpty();
        assertThat(notices.findPending()).singleElement()
                .satisfies(value -> assertThat(value.kind()).isEqualTo(NoticeKind.PAYMENT_APPROVED));
    }

    @Test
    void parallelDispatchCallsTheProviderOnlyOnce() throws Exception {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        CountDownLatch providerEntered = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        transport.beforeReturn(() -> {
            providerEntered.countDown();
            try {
                releaseProvider.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NoticeDispatchResult> first = pool.submit(() -> service.dispatch(notice.id()));
            assertThat(providerEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<NoticeDispatchResult> second = pool.submit(() -> service.dispatch(notice.id()));
            NoticeDispatchResult concurrent = second.get(5, TimeUnit.SECONDS);
            releaseProvider.countDown();
            NoticeDispatchResult winner = first.get(5, TimeUnit.SECONDS);

            assertThat(winner.sent()).isTrue();
            assertThat(concurrent.sent()).isFalse();
            assertThat(transport.sent).hasSize(1);
        } finally {
            releaseProvider.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void uncertainAcceptanceBecomesUnknownAndIsNeverResentBlindly() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        transport.queue(NoticeDeliveryReceipt.unknown("TIMEOUT_AFTER_SUBMIT"));

        NoticeDispatchResult first = service.dispatch(notice.id());
        NoticeDispatchResult second = service.dispatch(notice.id());

        assertThat(first.reason()).isEqualTo(OperationalNoticeService.DELIVERY_UNKNOWN);
        assertThat(second.reason()).isEqualTo(OperationalNoticeService.DELIVERY_UNKNOWN);
        assertThat(transport.sent).hasSize(1);
        OperationalNotice unknown = notices.findById(notice.id()).orElseThrow();
        assertThat(unknown.status()).isEqualTo(NoticeStatus.UNKNOWN);
        assertThat(unknown.failureCode()).isEqualTo("TIMEOUT_AFTER_SUBMIT");

        OperationalNotice resolved = service.resolveUnknown(notice.id(), unknown.version(),
                true, "provider-confirmed-1").orElseThrow();
        assertThat(resolved.status()).isEqualTo(NoticeStatus.SENT);
        assertThat(transport.sent).hasSize(1);
    }

    @Test
    void aKnownRejectionWaitsTheSendTimeoutBeforeRetryAndIsNotTreatedAsSent() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        OperationalNotice notice = service.paymentApproved(charge()).orElseThrow();
        transport.queue(NoticeDeliveryReceipt.rejected("INVALID_RECIPIENT"));

        NoticeDispatchResult rejected = service.dispatch(notice.id());
        assertThat(rejected.reason()).isEqualTo(OperationalNoticeService.DELIVERY_REJECTED);
        assertThat(notices.findById(notice.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.PENDING);

        NoticeDispatchResult tooSoon = service.dispatch(notice.id());
        assertThat(tooSoon.sent()).isFalse();
        assertThat(tooSoon.reason()).isEqualTo(OperationalNoticeService.RETRY_BACKOFF);
        assertThat(transport.sent).hasSize(1);

        clock.advance(properties.effectiveSendTimeout());
        NoticeDispatchResult retried = service.dispatch(notice.id());
        assertThat(retried.sent()).isTrue();
        assertThat(transport.sent).hasSize(2);
    }

    @Test
    void approvedNoticeUsesTheUnitCalendarLinkAndNotABriefingLocator() {
        grantConsent();
        inboundAt(NOW.minus(Duration.ofMinutes(5)));
        String booking = "https://calendar.app.google/fixture-unit-booking";
        OperationalNotice notice = notices.insertIfAbsent(OperationalNotice.briefingApproved(
                "handoff-1", "briefing-1", 2, CHARGE, UNIT, "conv", CONTACT,
                "DECOR_INTERIORES", "Decor Interiores", "Sala", booking, NOW)).notice();

        assertThat(service.dispatch(notice.id()).sent()).isTrue();
        assertThat(transport.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.BRIEFING_APPROVED);
            assertThat(outbound.body()).contains(booking).doesNotContain(BRIEFING_URL);
        });
    }

    private OperationalNoticeService service(NoticeProperties configured) {
        OperationalNoticeService value = new OperationalNoticeService(notices, preferences,
                conversations, transcript, addresses, locators, transport,
                new NoticeTemplateCatalog(configured), new CommercialPolicyService(), configured,
                () -> !funds.exhausted, clock);
        value.setOwnershipCoordinator(coordinator);
        return value;
    }

    private NoticeProperties enabledProperties() {
        NoticeProperties value = new NoticeProperties();
        value.setEnabled(true);
        value.setDispatchEnabled(true);
        value.setCustomerServiceWindow(Duration.ofHours(24));
        value.setClaimLease(Duration.ofSeconds(30));
        value.setSendTimeout(Duration.ofMinutes(2));
        return value;
    }

    private void grantConsent() {
        NoticePreferenceService preferenceService = new NoticePreferenceService(preferences,
                conversations);
        preferenceService.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        preferenceService.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED,
                "message-yes", "event-yes", "AVISOS SIM", NOW);
    }

    private ReceptionConversation conversation() {
        return ReceptionConversation.start("conv", CONTACT, NOW.minus(Duration.ofHours(2)))
                .bindContractingUnit(UNIT, "Sala", "environment-message", NOW.minus(Duration.ofHours(1)))
                .selectService("DECOR_INTERIORES", NOW.minus(Duration.ofMinutes(50)));
    }

    private void inboundAt(Instant at) {
        String id = UUID.randomUUID().toString();
        transcript.appendIfAbsent(new ReceptionMessage(id, "event-" + id, "correlation-" + id,
                "conv", CONTACT, ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "olá", null, null, at));
    }

    private PaymentCharge charge() {
        return PaymentCharge.pendingCreation(CHARGE, "conv", CONTACT, UNIT, "DECOR_INTERIORES",
                "terms-1", "https://fixtures.urbana.local/terms", new BigDecimal("400.00"),
                "briefing-hash", "idem-1", NOW.minus(Duration.ofMinutes(10)));
    }

    /** Simulates the operator taking over after the first gate read. */
    private static final class TakeoverConversations
            implements br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway {
        private final ReceptionConversation ai;
        private final ReceptionConversation human;
        private int reads;

        private TakeoverConversations(ReceptionConversation ai, ReceptionConversation human) {
            this.ai = ai;
            this.human = human;
        }

        @Override
        public java.util.Optional<ReceptionConversation> findByContactId(String contactId) {
            reads++;
            return java.util.Optional.of(reads >= 2 ? human : ai);
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            return conversation;
        }
    }
}
