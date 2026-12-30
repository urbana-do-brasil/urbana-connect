package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T08 public API seam. An approved unit gets a durable, unit-specific booking
 * link and context. Delivery is a fake transport: it records transport
 * acceptance only, never a Google reservation. Mongo is isolated and the
 * WhatsApp/Agenda providers are never called.
 */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "whatsapp.webhook.verify-token=test-subscribe-verify-token",
        "whatsapp.webhook.app-secret=test-meta-app-secret-0123456789abcdef",
        "urbana.briefing.challenge-ttl=10m",
        "urbana.briefing.session-ttl=7d",
        "urbana.briefing.max-attempts=3",
        "urbana.briefing.default-architect-id=arch-demo",
        "urbana.briefing.architect.mode=local-simulated",
        "urbana.briefing.architect.principals[0].id=arch-demo",
        "urbana.briefing.architect.principals[0].token=arch-demo-token",
        "urbana.briefing.architect.principals[1].id=arch-other",
        "urbana.briefing.architect.principals[1].token=arch-other-token",
        "urbana.briefing.review-base-url=https://painel.urbana.test",
        "operator.panel.api-token=operator-secret-not-for-briefing",
        "urbana.scheduling.enabled=true",
        "urbana.scheduling.booking-url=https://calendar.app.google/fixture-unit-booking",
        "urbana.scheduling.dispatch-enabled=true",
        "urbana.scheduling.scheduler-enabled=false",
        "urbana.notices.enabled=true",
        "urbana.notices.dispatch-enabled=true",
        "urbana.notices.locator-key=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
        "urbana.notices.reconcile-interval-ms=3600000",
        "urbana.notices.initial-delay-ms=3600000"
})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class SchedulingHandoffIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-20T12:00:00Z");
    private static final String ARCHITECT_TOKEN = "arch-demo-token";
    private static final String OTHER_ARCHITECT_TOKEN = "arch-other-token";
    private static final String BOOKING_URL = "https://calendar.app.google/fixture-unit-booking";
    private static final RecordingNoticeTransport TRANSPORT = new RecordingNoticeTransport();
    private static final MutableFundsState FUNDS = new MutableFundsState();

    private static final Path STORAGE;
    static {
        try {
            STORAGE = Files.createTempDirectory("urbana-scheduling-test-");
        } catch (IOException failure) {
            throw new IllegalStateException("unable to create scheduling test storage", failure);
        }
    }

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp77"));
        registry.add("urbana.briefing.storage-dir", STORAGE::toString);
    }

    @org.junit.jupiter.api.AfterAll
    static void removeStorage() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // isolated test directory cleanup
                }
            });
        }
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MongoTemplate mongoTemplate;
    @Autowired
    private BriefingDraftGateway drafts;
    @Autowired
    private ReceptionConversationGateway conversations;
    @Autowired
    private ReceptionTranscriptGateway transcript;
    @Autowired
    private ChannelAddressGateway addresses;
    @Autowired
    private SchedulingHandoffService scheduling;
    @Autowired
    private UnitSchedulingHandoffGateway handoffs;
    @Autowired
    private NoticePreferenceService preferences;
    @Autowired
    private OperationalNoticeService notices;
    @Autowired
    private OperationalNoticeGateway noticeGateway;
    @Autowired
    private MutableClock clock;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"briefing_drafts", "briefing_attachments",
                "reception_conversations", "reception_messages", "reception_channel_addresses",
                "unit_scheduling_handoffs", "operational_notices", "notice_preferences",
                "briefing_locators"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        FUNDS.exhausted = false;
        TRANSPORT.clear();
    }

    @Test
    void approvalQueuesOneUnitWhileAnotherStaysPendingWithoutCrossUnitLeak() throws Exception {
        conversation("conv-a", "poc:ana", false, START.minus(Duration.ofHours(1)));
        conversation("conv-b", "poc:bia", false, START.minus(Duration.ofHours(1)));
        String briefingA = awaitingReview("a", "conv-a", "poc:ana", "Sala");
        String briefingB = awaitingReview("b", "conv-b", "poc:bia", "Quarto");

        approve(briefingA).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.readyForScheduling").value(true));
        assertThat(scheduling.reconcileApproved()).isEqualTo(1);

        // The other unit remains in its own pending state.
        mvc.perform(get("/api/briefing/architect/" + briefingB)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        JsonNode firstQueue = queue(ARCHITECT_TOKEN);
        assertThat(firstQueue.get("items")).hasSize(1);
        JsonNode first = firstQueue.get("items").get(0);
        assertThat(first.get("briefingId").asText()).isEqualTo(briefingA);
        assertThat(first.get("contractingUnitId").asText()).isEqualTo("unit-a");
        assertThat(first.get("environmentName").asText()).isEqualTo("Sala");
        assertThat(first.get("bookingUrl").asText()).isEqualTo(BOOKING_URL);
        assertThat(first.get("deliveryStatus").asText()).isEqualTo("HANDOFF_READY");
        assertThat(first.get("sentAt").isNull()).isFalse();
        assertThat(first.get("handoffReadyAt").isNull()).isFalse();
        assertThat(first.get("handoffReady").asBoolean()).isTrue();
        assertThat(firstQueue.get("queuedCount").asInt()).isZero();
        assertThat(firstQueue.get("handoffReadyCount").asInt()).isEqualTo(1);
        assertThat(firstQueue.toString()).doesNotContain("Quarto", "poc:ana", "notas privadas");

        assertThat(TRANSPORT.sent).singleElement().satisfies(sent -> {
            assertThat(sent.body())
                    .contains("Decor Interiores (Sala)", BOOKING_URL)
                    .doesNotContain("Quarto", "poc:ana", "notas privadas", "briefing-b");
        });

        // The second unit can advance later without changing the first handoff.
        clock.advance(Duration.ofSeconds(1));
        approve(briefingB).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        scheduling.reconcileApproved();

        JsonNode secondQueue = queue(ARCHITECT_TOKEN);
        assertThat(secondQueue.get("items")).hasSize(2);
        assertThat(secondQueue.get("items").get(0).get("briefingId").asText()).isEqualTo(briefingA);
        assertThat(secondQueue.get("items").get(1).get("briefingId").asText()).isEqualTo(briefingB);
        assertThat(secondQueue.get("items").get(1).get("contractingUnitId").asText()).isEqualTo("unit-b");
        assertThat(TRANSPORT.sent).hasSize(2);
        assertThat(TRANSPORT.sent.get(1).body()).contains("Quarto")
                .doesNotContain("Sala", "poc:ana");

        // Repeating the same approval is idempotent and never resends.
        approve(briefingA).andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        scheduling.reconcileApproved();
        scheduling.reconcileApproved();
        assertThat(queue(ARCHITECT_TOKEN).get("items")).hasSize(2);
        assertThat(TRANSPORT.sent).hasSize(2);
    }

    @Test
    void approvalDeliversOneLinkPerUnitAfterWithdrawalOrAbsenceAndRepeatedApprovalDoesNotDuplicate()
            throws Exception {
        conversation("conv-shared", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String withdrawn = awaitingReviewWithPreference("sala-recusada", "conv-shared", "poc:ana",
                "Sala", NoticePreferenceStatus.WITHDRAWN);
        String absent = awaitingReviewWithPreference("cozinha-sem-escolha", "conv-shared", "poc:ana",
                "Cozinha", null);

        approve(withdrawn).andExpect(status().isOk());
        approve(absent).andExpect(status().isOk());
        assertThat(scheduling.reconcileApproved()).isEqualTo(2);

        assertThat(preferences.find("poc:ana", "unit-sala-recusada").orElseThrow().status())
                .isEqualTo(NoticePreferenceStatus.WITHDRAWN);
        assertThat(preferences.find("poc:ana", "unit-cozinha-sem-escolha")).isEmpty();
        assertThat(TRANSPORT.attempts).hasSize(2);
        assertThat(TRANSPORT.sent).hasSize(2);
        assertThat(TRANSPORT.sent).extracting(OutboundNotice::body)
                .anySatisfy(body -> assertThat(body)
                        .contains("Decor Interiores (Sala)", BOOKING_URL)
                        .doesNotContain("Cozinha"))
                .anySatisfy(body -> assertThat(body)
                        .contains("Decor Interiores (Cozinha)", BOOKING_URL)
                        .doesNotContain("Sala"));
        JsonNode queue = queue(ARCHITECT_TOKEN);
        assertThat(queue.get("items")).hasSize(2);
        for (JsonNode item : queue.get("items")) {
            assertThat(item.get("deliveryStatus").asText()).isEqualTo("HANDOFF_READY");
            assertThat(item.get("bookingUrl").asText()).isEqualTo(BOOKING_URL);
            assertThat(item.get("sentAt").isNull()).isFalse();
        }

        // Repeating one approval and reconciling twice never creates a second handoff or send.
        approve(withdrawn).andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        scheduling.reconcileApproved();
        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(2);
        assertThat(queue(ARCHITECT_TOKEN).get("items")).hasSize(2);

        var views = scheduling.handoffsFor("poc:ana", "conv-shared");
        assertThat(views).hasSize(2);
        var reply = SchedulingQueryResponder.respond(views);
        assertThat(reply.channelMessage())
                .contains("Decor Interiores (Sala)", "Decor Interiores (Cozinha)",
                        BOOKING_URL, "já foi encaminhado");
        assertThat(reply.storedMessage()).doesNotContain(BOOKING_URL, "https://");
        assertThat(scheduling.handoffsFor("poc:bia", "conv-shared")).isEmpty();
    }

    @Test
    void failedDeliveryBacksOffAndRecoversOnceAfterTheRetryInterval() throws Exception {
        conversation("conv-retry", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReview("retry", "conv-retry", "poc:ana", "Sala");
        TRANSPORT.queue(NoticeDeliveryReceipt.rejected("INVALID_RECIPIENT"));

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        UnitSchedulingHandoff failed = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        OperationalNotice notice = notices.find("notice:approved:" + failed.id()).orElseThrow();
        assertThat(failed.isQueued()).isTrue();
        assertThat(failed.deliveryBlockedReason()).isEqualTo("DELIVERY_REJECTED");
        assertThat(failed.sentAt()).isNull();
        assertThat(notice.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(notice.blockedReason()).isEqualTo("DELIVERY_REJECTED");
        assertThat(TRANSPORT.attempts).hasSize(1);
        assertThat(TRANSPORT.sent).isEmpty();
        var failedReply = SchedulingQueryResponder.respond(
                scheduling.handoffsFor("poc:ana", "conv-retry"));
        assertThat(failedReply.channelMessage())
                .contains("recusou", "ainda não foi", "arquiteta")
                .doesNotContain(BOOKING_URL);

        // The next automatic ticks inside send-timeout must not hammer the provider.
        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(1);
        UnitSchedulingHandoff stillFailed = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        assertThat(stillFailed.deliveryBlockedReason()).isEqualTo("DELIVERY_REJECTED");
        assertThat(notices.find(notice.id()).orElseThrow().version()).isEqualTo(notice.version());

        clock.advance(Duration.ofMinutes(2).plusSeconds(1));
        scheduling.reconcileApproved();

        UnitSchedulingHandoff recovered = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        assertThat(recovered.isHandoffReady()).isTrue();
        assertThat(recovered.sentAt()).isNotNull();
        assertThat(recovered.deliveryBlockedReason()).isNull();
        assertThat(TRANSPORT.attempts).hasSize(2);
        assertThat(TRANSPORT.sent).hasSize(1);
        assertThat(SchedulingQueryResponder.respond(
                scheduling.handoffsFor("poc:ana", "conv-retry")).channelMessage())
                .contains("Decor Interiores (Sala)", BOOKING_URL, "já foi encaminhado");

        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(2);
    }

    @Test
    void missingRecipientBlocksWithoutTransportAndRecoversAfterAddressIsRecorded() throws Exception {
        conversation("conv-no-address", "poc:bia", false, START.minus(Duration.ofHours(1)), false);
        String briefing = awaitingReview("sem-canal", "conv-no-address", "poc:bia", "Sala");

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        UnitSchedulingHandoff blocked = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        OperationalNotice notice = notices.find("notice:approved:" + blocked.id()).orElseThrow();
        assertThat(blocked.isQueued()).isTrue();
        assertThat(blocked.deliveryBlockedReason()).isEqualTo("RECIPIENT_UNAVAILABLE");
        assertThat(blocked.sentAt()).isNull();
        assertThat(notice.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(notice.blockedReason()).isEqualTo("WAITING_RECIPIENT");
        assertThat(TRANSPORT.attempts).isEmpty();
        assertThat(TRANSPORT.sent).isEmpty();
        assertThat(SchedulingQueryResponder.respond(
                scheduling.handoffsFor("poc:bia", "conv-no-address")).channelMessage())
                .contains("ainda não foi enviado", "número", "arquiteta")
                .doesNotContain(BOOKING_URL);

        addresses.remember("poc:bia", "5511888888888");
        scheduling.dispatchPending();

        UnitSchedulingHandoff recovered = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        assertThat(recovered.isHandoffReady()).isTrue();
        assertThat(recovered.sentAt()).isNotNull();
        assertThat(TRANSPORT.attempts).hasSize(1);
        assertThat(TRANSPORT.sent).hasSize(1);
        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(1);
    }

    @Test
    void oldConsentCancellationIsRearmedOnceAndDeliveredWithoutConsent() throws Exception {
        conversation("conv-old-rule", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReviewWithPreference("antigo", "conv-old-rule", "poc:ana",
                "Sala", NoticePreferenceStatus.WITHDRAWN);
        approve(briefing).andExpect(status().isOk());
        Instant now = clock.instant();
        String unit = "unit-antigo";
        String handoffId = UUID.nameUUIDFromBytes((briefing + ":1").getBytes(StandardCharsets.UTF_8))
                .toString();
        handoffs.insertIfAbsent(UnitSchedulingHandoff.queued(handoffId, briefing, 1,
                "charge-antigo", unit, "conv-old-rule", "poc:ana", "arch-demo",
                "DECOR_INTERIORES", "Decor Interiores", "Sala", BOOKING_URL, now));
        noticeGateway.insertIfAbsent(new OperationalNotice("notice:approved:" + handoffId,
                NoticeKind.BRIEFING_APPROVED, "poc:ana", "conv-old-rule", unit, "charge-antigo",
                briefing, 1, handoffId, "DECOR_INTERIORES", "Decor Interiores", "Sala",
                BOOKING_URL, NoticeStatus.CANCELLED, "CONSENT_WITHDRAWN", null, null, null, null,
                null, null, 0, null, null, now, now, 1));

        scheduling.reconcileApproved();

        UnitSchedulingHandoff recovered = handoffs.findById(handoffId).orElseThrow();
        OperationalNotice delivered = notices.find("notice:approved:" + handoffId).orElseThrow();
        assertThat(recovered.isHandoffReady()).isTrue();
        assertThat(recovered.sentAt()).isNotNull();
        assertThat(delivered.status()).isEqualTo(NoticeStatus.SENT);
        assertThat(delivered.attemptCount()).isOne();
        assertThat(TRANSPORT.attempts).hasSize(1);
        assertThat(TRANSPORT.sent).hasSize(1);
        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(1);
    }

    @Test
    void unknownDeliveryIsNeverResentAndRecoversAfterOperatorConfirmation() throws Exception {
        conversation("conv-unknown", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReview("unknown", "conv-unknown", "poc:ana", "Sala");
        TRANSPORT.queue(NoticeDeliveryReceipt.unknown("META_TIMEOUT"));

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        UnitSchedulingHandoff uncertain = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        OperationalNotice notice = notices.find("notice:approved:" + uncertain.id()).orElseThrow();
        assertThat(uncertain.isQueued()).isTrue();
        assertThat(uncertain.deliveryBlockedReason()).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(notice.status()).isEqualTo(NoticeStatus.UNKNOWN);
        assertThat(notice.blockedReason()).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(TRANSPORT.attempts).hasSize(1);
        assertThat(TRANSPORT.sent).isEmpty();

        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(1);
        assertThat(SchedulingQueryResponder.respond(
                scheduling.handoffsFor("poc:ana", "conv-unknown")).channelMessage())
                .contains("Não tenho confirmação", "não vou reenviar automaticamente", "arquiteta")
                .doesNotContain(BOOKING_URL);

        OperationalNotice resolved = notices.resolveUnknown(notice.id(), notice.version(),
                true, "wamid-operator-confirmed").orElseThrow();
        assertThat(resolved.status()).isEqualTo(NoticeStatus.SENT);

        scheduling.dispatchPending();
        UnitSchedulingHandoff recovered = handoffs.findByBriefingRevision(briefing, 1).orElseThrow();
        assertThat(recovered.isHandoffReady()).isTrue();
        assertThat(recovered.sentAt()).isNotNull();
        assertThat(recovered.deliveryBlockedReason()).isNull();
        assertThat(TRANSPORT.attempts).hasSize(1);
        scheduling.reconcileApproved();
        scheduling.dispatchPending();
        assertThat(TRANSPORT.attempts).hasSize(1);
    }

    @Test
    void humanPauseKeepsTheLinkQueuedAndNoTransportIsCalled() throws Exception {
        conversation("conv-human", "poc:ana", true, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReview("human", "conv-human", "poc:ana", "Sala");

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        JsonNode queue = queue(ARCHITECT_TOKEN);
        JsonNode item = queue.get("items").get(0);
        assertThat(item.get("deliveryStatus").asText()).isEqualTo("QUEUED");
        assertThat(item.get("handoffReady").asBoolean()).isFalse();
        assertThat(item.get("sentAt").isNull()).isTrue();
        assertThat(item.get("handoffReadyAt").isNull()).isTrue();
        assertThat(item.get("deliveryBlockedReason").asText()).isEqualTo("HUMAN_PAUSE");
        assertThat(queue.get("queuedCount").asInt()).isEqualTo(1);
        assertThat(queue.get("handoffReadyCount").asInt()).isZero();
        assertThat(TRANSPORT.sent).isEmpty();

        // Explicit recovery after the pause: the queued link can be attempted
        // without creating a second handoff.
        conversations.save(ReceptionConversation.start("conv-human", "poc:ana", clock.instant()));
        scheduling.dispatchPending();

        JsonNode recovered = queue(ARCHITECT_TOKEN).get("items").get(0);
        assertThat(recovered.get("deliveryStatus").asText()).isEqualTo("HANDOFF_READY");
        assertThat(recovered.get("deliveryBlockedReason").isNull()).isTrue();
        assertThat(TRANSPORT.sent).hasSize(1);
    }

    @Test
    void exhaustedFundsSuppressTheAutomaticDelivery() throws Exception {
        conversation("conv-funds", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReview("funds", "conv-funds", "poc:ana", "Sala");
        FUNDS.exhausted = true;

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        JsonNode queued = queue(ARCHITECT_TOKEN).get("items").get(0);
        assertThat(queued.get("deliveryStatus").asText()).isEqualTo("QUEUED");
        assertThat(queued.get("deliveryBlockedReason").asText()).isEqualTo("FUNDS_PAUSE");
        assertThat(TRANSPORT.sent).isEmpty();

        FUNDS.exhausted = false;
        scheduling.dispatchPending();
        assertThat(queue(ARCHITECT_TOKEN).get("items").get(0).get("deliveryStatus").asText())
                .isEqualTo("HANDOFF_READY");
        assertThat(TRANSPORT.sent).hasSize(1);
    }

    @Test
    void closedWhatsAppWindowSuppressesUntilANewInboundArrives() throws Exception {
        conversation("conv-window", "poc:ana", false, START.minus(Duration.ofHours(25)));
        String briefing = awaitingReview("window", "conv-window", "poc:ana", "Sala");

        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();

        JsonNode queued = queue(ARCHITECT_TOKEN).get("items").get(0);
        assertThat(queued.get("deliveryStatus").asText()).isEqualTo("QUEUED");
        assertThat(queued.get("deliveryBlockedReason").asText()).isEqualTo("WINDOW_CLOSED");
        assertThat(TRANSPORT.sent).isEmpty();

        inbound("conv-window", "poc:ana", clock.instant().minus(Duration.ofMinutes(1)));
        scheduling.dispatchPending();
        assertThat(queue(ARCHITECT_TOKEN).get("items").get(0).get("deliveryStatus").asText())
                .isEqualTo("HANDOFF_READY");
        assertThat(TRANSPORT.sent).hasSize(1);
    }

    @Test
    void onlyTheAssignedArchitectCanReadTheSchedulingQueueOrAHandoff() throws Exception {
        conversation("conv-auth", "poc:ana", false, START.minus(Duration.ofHours(1)));
        String briefing = awaitingReview("auth", "conv-auth", "poc:ana", "Sala");
        approve(briefing).andExpect(status().isOk());
        scheduling.reconcileApproved();
        String handoffId = queue(ARCHITECT_TOKEN).get("items").get(0).get("id").asText();

        mvc.perform(get("/api/briefing/architect/scheduling/queue"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/scheduling/queue")
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.queuedCount").value(0));
        mvc.perform(get("/api/briefing/architect/scheduling/" + handoffId)
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/briefing/architect/scheduling/" + handoffId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.briefingId").value(briefing))
                .andExpect(jsonPath("$.bookingUrl").value(BOOKING_URL))
                .andExpect(content().string(not(containsString("poc:ana"))));
    }

    private ResultActions approve(String briefingId) throws Exception {
        return mvc.perform(post("/api/briefing/architect/" + briefingId + "/review")
                .header("Authorization", "Bearer " + ARCHITECT_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "decision", "APPROVED", "missingItems", List.of()))));
    }

    private JsonNode queue(String token) throws Exception {
        String body = mvc.perform(get("/api/briefing/architect/scheduling/queue")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private String awaitingReview(String suffix, String conversationId, String contactId,
                                  String environment) {
        return awaitingReviewWithPreference(suffix, conversationId, contactId, environment,
                NoticePreferenceStatus.GRANTED);
    }

    private String awaitingReviewWithPreference(String suffix, String conversationId, String contactId,
                                                String environment, NoticePreferenceStatus decision) {
        Instant now = clock.instant();
        String unitId = "unit-" + suffix;
        BriefingDraft draft = new BriefingDraft("briefing-" + suffix, "charge-" + suffix,
                unitId, conversationId, contactId, "DECOR_INTERIORES", "arch-demo",
                environment, new BigDecimal("3.0"), new BigDecimal("4.0"), null,
                "notas privadas", BriefingDraft.AWAITING_REVIEW, now.minus(Duration.ofMinutes(30)),
                null, null, List.of(), List.of(), 1, now.minus(Duration.ofHours(1)),
                now.minus(Duration.ofMinutes(30)), 1);
        if (decision != null) {
            preferences.offer(contactId, unitId, conversationId, "terms-" + suffix,
                    "outbound-terms-" + suffix, now);
            preferences.recordChoice(contactId, unitId, decision,
                    "choice-" + suffix, "event-choice-" + suffix,
                    decision == NoticePreferenceStatus.GRANTED ? "AVISOS SIM" : "AVISOS NÃO", now);
        }
        return drafts.create(draft).id();
    }

    private void conversation(String conversationId, String contactId, boolean human, Instant lastInbound) {
        conversation(conversationId, contactId, human, lastInbound, true);
    }

    private void conversation(String conversationId, String contactId, boolean human,
                              Instant lastInbound, boolean rememberAddress) {
        ReceptionConversation conversation = conversations.save(ReceptionConversation.start(
                conversationId, contactId, clock.instant().minus(Duration.ofHours(2))));
        if (human) {
            conversations.save(conversation.requestHumanHandoff("pedido de atendimento", clock.instant()));
        }
        inbound(conversationId, contactId, lastInbound);
        if (rememberAddress) {
            addresses.remember(contactId, phoneFor(contactId));
        }
    }

    private void inbound(String conversationId, String contactId, Instant at) {
        String id = UUID.randomUUID().toString();
        transcript.appendIfAbsent(new ReceptionMessage(id, "event-" + id, "corr-" + id,
                conversationId, contactId, ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "olá", null, null, at));
    }

    private static String phoneFor(String contactId) {
        return "poc:ana".equals(contactId) ? "5511999999999" : "5511888888888";
    }

    static final class RecordingNoticeTransport implements NoticeTransport {
        private final List<OutboundNotice> attempts = new CopyOnWriteArrayList<>();
        private final List<OutboundNotice> sent = new CopyOnWriteArrayList<>();
        private final Queue<NoticeDeliveryReceipt> queued = new ArrayDeque<>();

        @Override
        public NoticeDeliveryReceipt send(OutboundNotice notice) {
            attempts.add(notice);
            NoticeDeliveryReceipt receipt = queued.poll();
            if (receipt == null) {
                receipt = NoticeDeliveryReceipt.accepted("fake-" + attempts.size());
            }
            if (receipt.outcome() == br.com.urbana.connect.domain.notice.model.NoticeDeliveryOutcome.ACCEPTED) {
                sent.add(notice);
            }
            return receipt;
        }

        void queue(NoticeDeliveryReceipt receipt) {
            queued.add(receipt);
        }

        void clear() {
            attempts.clear();
            sent.clear();
            queued.clear();
        }
    }

    static final class MutableFundsState implements AiFundsStateGateway {
        private boolean exhausted;

        @Override
        public Optional<AiFundsState> find() {
            if (!exhausted) {
                return Optional.empty();
            }
            return Optional.of(new AiFundsState(AiFundsState.SINGLETON_ID, 1L, BigDecimal.ZERO,
                    new BigDecimal("10.00"), new BigDecimal("10.00"), "2026-11", BigDecimal.ZERO,
                    new BigDecimal("10.00"), false, false, START, 0));
        }

        @Override
        public AiFundsState save(AiFundsState state) {
            return state;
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

        void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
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
    static class TestSchedulingConfiguration {
        @Bean
        @Primary
        MutableClock schedulingTestClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        NoticeTransport schedulingTestTransport() {
            return TRANSPORT;
        }

        @Bean
        @Primary
        ReceptionTranscriptGateway schedulingTestTranscript(SpringDataReceptionMessageRepository repository) {
            return new MongoReceptionTranscriptGateway(repository);
        }

        @Bean
        @Primary
        AiFundsGate schedulingTestFundsGate() {
            return new AiFundsGate(FUNDS);
        }

        @Bean
        ReceptionTurnCoordinator schedulingTestCoordinator() {
            return new ReceptionTurnCoordinator();
        }
    }
}
