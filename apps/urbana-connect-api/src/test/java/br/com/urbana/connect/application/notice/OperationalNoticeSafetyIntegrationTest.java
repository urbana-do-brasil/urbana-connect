package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.briefing.BriefingRetentionService;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Isolated Mongo/application seam for the #78/#79 safety coupling. No real
 * provider, backup, file mount or external credential is used.
 */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "urbana.notices.enabled=true",
        "urbana.notices.dispatch-enabled=true",
        "urbana.notices.ownership-topology=jvm-local",
        "urbana.notices.locator-key=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
        "urbana.notices.reconcile-interval-ms=3600000",
        "urbana.notices.initial-delay-ms=3600000",
        "urbana.scheduling.enabled=true",
        "urbana.scheduling.booking-url=https://calendar.app.google/fixture-safety-booking",
        "urbana.scheduling.dispatch-enabled=false",
        "urbana.scheduling.scheduler-enabled=false",
        "whatsapp.webhook.verify-token=test-subscribe-verify-token",
        "whatsapp.webhook.app-secret=test-meta-app-secret-0123456789abcdef",
        "urbana.briefing.challenge-ttl=10m",
        "urbana.briefing.session-ttl=7d",
        "urbana.briefing.max-attempts=3",
        "urbana.briefing.architect.mode=deny",
        "urbana.briefing.retention.scheduler-enabled=false",
        "operator.panel.api-token=operator-secret"
})
@Testcontainers
class OperationalNoticeSafetyIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-20T12:00:00Z");
    private static final String CONTACT = "poc:ana";
    private static final String UNIT = "unit-safety";
    private static final String CONVERSATION = "conversation-safety";
    private static final String CHARGE = "charge-safety";
    private static final String BRIEFING_URL = "https://briefing.urbana.test/briefing/safety-token";
    private static final RecordingTransport TRANSPORT = new RecordingTransport();

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp78safety"));
    }

    @Autowired
    private MongoTemplate mongoTemplate;
    @Autowired
    private ReceptionConversationGateway conversations;
    @Autowired
    private ReceptionTranscriptGateway transcript;
    @Autowired
    private ChannelAddressGateway addresses;
    @Autowired
    private BriefingDraftGateway drafts;
    @Autowired
    private BriefingRetentionService retentionService;
    @Autowired
    private BriefingRetentionGateway retentionGateway;
    @Autowired
    private OperationalNoticeService notices;
    @Autowired
    private OperationalNoticeGateway noticeGateway;
    @Autowired
    private NoticePreferenceService preferences;
    @Autowired
    private BriefingLocatorVault locators;
    @Autowired
    private MutableClock clock;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"briefing_drafts", "briefing_attachments",
                "briefing_retention_dispositions", "operational_notices", "notice_preferences",
                "briefing_locators", "reception_conversations", "reception_messages",
                "reception_channel_addresses"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        TRANSPORT.clear();
        conversation();
        grant();
    }

    @Test
    void disposalCancelsPendingNoticesAndErasesOnlyTheExactLocator() {
        String briefingId = draft("briefing-safety", CHARGE, UNIT, BriefingDraft.DRAFT, 1);
        locators.record(CHARGE, UNIT, BRIEFING_URL, START);
        locators.record("charge-other", "unit-other",
                "https://briefing.urbana.test/briefing/other-token", START);
        OperationalNotice paid = noticeGateway.insertIfAbsent(OperationalNotice.paymentApproved(
                CHARGE, UNIT, CONVERSATION, CONTACT, "DECOR_INTERIORES", "Decor Interiores",
                "Sala", START)).notice();
        OperationalNotice other = noticeGateway.insertIfAbsent(OperationalNotice.paymentApproved(
                "charge-other", "unit-other", "conversation-other", "poc:bia",
                "DECOR_INTERIORES", "Decor Interiores", "Quarto", START)).notice();

        retentionService.requestCancellation(briefingId, "cancelamento solicitado", "ops");
        BriefingRetention disposed = retentionService.decideCancellation(briefingId, "DEFINITIVE",
                "cancelamento autorizado", "ops");

        assertThat(disposed.isDisposed()).isTrue();
        assertThat(notices.find(paid.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.CANCELLED);
        assertThat(notices.find(other.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.PENDING);
        assertThat(locators.resolve(CHARGE, UNIT)).isEmpty();
        assertThat(locators.resolve("charge-other", "unit-other")).isPresent();
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void aDisposingTombstoneBlocksWithoutWaitingForPhysicalPurge() {
        String briefingId = draft("briefing-disposing", CHARGE, UNIT, BriefingDraft.DRAFT, 1);
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow();
        BriefingRetention disposing = BriefingRetention.newFor(draft, START)
                .requestCancellation("cancelamento solicitado", "ops", START)
                .decideCancellation("DEFINITIVE", "cancelamento autorizado", "ops", START)
                .beginDisposal("ops", "TEST_DISPOSING", START, LocalDate.of(2026, 11, 20));
        retentionGateway.create(disposing);
        OperationalNotice late = noticeGateway.insertIfAbsent(OperationalNotice.paymentApproved(
                "charge-disposing", UNIT, CONVERSATION, CONTACT, "DECOR_INTERIORES",
                "Decor Interiores", "Sala", START.plusSeconds(1))).notice();

        NoticeDispatchResult result = notices.dispatch(late.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.BRIEFING_DISPOSING);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void aPaidNoticeQueuedAfterDisposalIsCancelledBeforeAnyLocatorRead() {
        String briefingId = draft("briefing-late", CHARGE, UNIT, BriefingDraft.DRAFT, 1);
        retentionService.requestCancellation(briefingId, "cancelamento solicitado", "ops");
        retentionService.decideCancellation(briefingId, "DEFINITIVE", "cancelamento autorizado",
                "ops");
        OperationalNotice late = noticeGateway.insertIfAbsent(OperationalNotice.paymentApproved(
                "charge-late", UNIT, CONVERSATION, CONTACT, "DECOR_INTERIORES",
                "Decor Interiores", "Sala", START.plusSeconds(1))).notice();

        NoticeDispatchResult result = notices.dispatch(late.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.BRIEFING_DISPOSED);
        assertThat(notices.find(late.id()).orElseThrow().status())
                .isEqualTo(NoticeStatus.CANCELLED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void aCorrectionNoticeForADisposedUnitIsCancelled() {
        String briefingId = draft("briefing-correction-disposed", CHARGE, UNIT,
                BriefingDraft.CHANGES_REQUESTED, 1);
        retentionService.requestCancellation(briefingId, "cancelamento solicitado", "ops");
        retentionService.decideCancellation(briefingId, "DEFINITIVE", "cancelamento autorizado",
                "ops");
        OperationalNotice correction = noticeGateway.insertIfAbsent(
                OperationalNotice.correctionRequested(briefingId, 1, CHARGE, UNIT, CONVERSATION,
                        CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala", START)).notice();

        NoticeDispatchResult result = notices.dispatch(correction.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.BRIEFING_DISPOSED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void anApprovedNoticeWithABookingUrlIsCancelledAfterDisposal() {
        String briefingId = draft("briefing-approved-disposed", CHARGE, UNIT,
                BriefingDraft.APPROVED, 1);
        retentionService.requestCancellation(briefingId, "cancelamento solicitado", "ops");
        retentionService.decideCancellation(briefingId, "DEFINITIVE", "cancelamento autorizado",
                "ops");
        OperationalNotice approved = noticeGateway.insertIfAbsent(OperationalNotice.briefingApproved(
                "handoff-safety", briefingId, 1, CHARGE, UNIT, CONVERSATION, CONTACT,
                "DECOR_INTERIORES", "Decor Interiores", "Sala",
                "https://calendar.app.google/after-disposal", START.plusSeconds(1))).notice();

        NoticeDispatchResult result = notices.dispatch(approved.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.BRIEFING_DISPOSED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void staleCorrectionRevisionIsCancelledWithoutSending() {
        String briefingId = draft("briefing-correction", CHARGE, UNIT,
                BriefingDraft.CHANGES_REQUESTED, 2);
        OperationalNotice correction = noticeGateway.insertIfAbsent(
                OperationalNotice.correctionRequested(briefingId, 1, CHARGE, UNIT, CONVERSATION,
                        CONTACT, "DECOR_INTERIORES", "Decor Interiores", "Sala", START)).notice();

        NoticeDispatchResult result = notices.dispatch(correction.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.STALE_CORRECTION_REVISION);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void staleApprovalRevisionIsCancelledWithoutUsingTheBookingUrl() {
        String briefingId = draft("briefing-approved-stale", CHARGE, UNIT,
                BriefingDraft.APPROVED, 1);
        OperationalNotice approved = noticeGateway.insertIfAbsent(OperationalNotice.briefingApproved(
                "handoff-stale", briefingId, 2, CHARGE, UNIT, CONVERSATION, CONTACT,
                "DECOR_INTERIORES", "Decor Interiores", "Sala",
                "https://calendar.app.google/stale-booking", START)).notice();

        NoticeDispatchResult result = notices.dispatch(approved.id());

        assertThat(result.reason()).isEqualTo(OperationalNoticeService.STALE_BRIEFING_APPROVAL);
        assertThat(result.status()).isEqualTo(NoticeStatus.CANCELLED);
        assertThat(TRANSPORT.sent).isEmpty();
    }

    private void conversation() {
        ReceptionConversation value = conversations.save(ReceptionConversation.start(CONVERSATION,
                CONTACT, START.minus(Duration.ofHours(1))));
        value = conversations.save(value.bindContractingUnit(UNIT, "Sala", "environment-safety",
                START.minus(Duration.ofMinutes(50))));
        conversations.save(value.selectService("DECOR_INTERIORES", START.minus(Duration.ofMinutes(40))));
        addresses.remember(CONTACT, "5511999999999");
        String id = UUID.randomUUID().toString();
        transcript.appendIfAbsent(new ReceptionMessage(id, "event-" + id, "correlation-" + id,
                CONVERSATION, CONTACT, ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "olá", null, null,
                START.minus(Duration.ofMinutes(1))));
    }

    private void grant() {
        preferences.offer(CONTACT, UNIT, CONVERSATION, "terms-safety", "outbound-terms", START);
        preferences.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED, "message-yes",
                "event-yes", "AVISOS SIM", START);
    }

    private String draft(String id, String chargeId, String unitId, String status, long revision) {
        Instant submitted = BriefingDraft.AWAITING_REVIEW.equals(status)
                || BriefingDraft.APPROVED.equals(status)
                || BriefingDraft.CHANGES_REQUESTED.equals(status)
                ? START.minus(Duration.ofMinutes(20)) : null;
        Instant reviewed = BriefingDraft.APPROVED.equals(status)
                || BriefingDraft.CHANGES_REQUESTED.equals(status)
                ? START.minus(Duration.ofMinutes(10)) : null;
        String reviewer = reviewed == null ? null : "arch-demo";
        List<String> missing = BriefingDraft.CHANGES_REQUESTED.equals(status)
                ? List.of("Confirme a largura.") : List.of();
        List<String> correctionFields = BriefingDraft.CHANGES_REQUESTED.equals(status)
                ? List.of("MEASUREMENTS") : List.of();
        BriefingDraft draft = new BriefingDraft(id, chargeId, unitId, CONVERSATION, CONTACT,
                "DECOR_INTERIORES", "arch-demo", "Sala", new BigDecimal("3.5"),
                new BigDecimal("4.2"), null, "notas privadas", status, submitted, reviewed,
                reviewer, missing, correctionFields, revision, START.minus(Duration.ofHours(1)),
                START.minus(Duration.ofMinutes(10)), 1);
        return drafts.create(draft).id();
    }

    static final class RecordingTransport implements NoticeTransport {
        private final List<OutboundNotice> sent = new ArrayList<>();

        @Override
        public br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt send(
                OutboundNotice notice) {
            sent.add(notice);
            return br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt
                    .accepted("fake-" + sent.size());
        }

        void clear() {
            sent.clear();
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant value) {
            this.instant = value;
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

    @TestConfiguration(proxyBeanMethods = false)
    static class SafetyTestConfiguration {
        @Bean
        @Primary
        MutableClock noticeSafetyClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        NoticeTransport noticeSafetyTransport() {
            return TRANSPORT;
        }

        @Bean
        @Primary
        ReceptionTranscriptGateway noticeSafetyTranscript(
                SpringDataReceptionMessageRepository repository) {
            return new MongoReceptionTranscriptGateway(repository);
        }

        @Bean
        ReceptionTurnCoordinator noticeSafetyCoordinator() {
            return new ReceptionTurnCoordinator();
        }
    }
}
