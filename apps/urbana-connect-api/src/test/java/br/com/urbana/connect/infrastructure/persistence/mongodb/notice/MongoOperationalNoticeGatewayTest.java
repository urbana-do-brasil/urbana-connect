package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Mongo seam for the durable operational-notice outbox. It exercises the real
 * Spring Data repository and MongoTemplate across the dispatch, rejection,
 * uncertainty, expiry and cancellation transitions. No provider is called.
 */
@SpringBootTest
@Testcontainers
class MongoOperationalNoticeGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final Instant LEASE = NOW.plusSeconds(30);

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp-notices"));
    }

    @Autowired
    private SpringDataOperationalNoticeRepository repository;

    @Autowired
    private MongoTemplate mongoTemplate;

    private OperationalNoticeGateway gateway;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "operational_notices");
        gateway = new MongoOperationalNoticeGateway(repository, mongoTemplate);
    }

    @Test
    void insertIfAbsentKeepsTheFirstDeterministicNoticeAndFindByIdRoundTrips() {
        OperationalNotice first = paymentNotice("charge-one", "unit-one", NOW);

        assertThat(gateway.findById(first.id())).isEmpty();
        assertThat(gateway.findPending()).isEmpty();

        OperationalNoticeGateway.InsertResult created = gateway.insertIfAbsent(first);
        assertThat(created.created()).isTrue();
        assertThat(created.notice()).isEqualTo(first);

        OperationalNotice duplicate = gateway.insertIfAbsent(
                paymentNotice("charge-one", "unit-one", NOW.plusSeconds(5))).notice();
        assertThat(gateway.insertIfAbsent(duplicate).created()).isFalse();
        assertThat(duplicate.createdAt()).isEqualTo(NOW);
        assertThat(duplicate.status()).isEqualTo(NoticeStatus.PENDING);
        assertThat(duplicate.version()).isZero();

        assertThat(gateway.findById(first.id())).contains(duplicate);
        assertThat(gateway.findById("notice:paid:missing:unit")).isEmpty();
        assertThat(gateway.findPending()).extracting(OperationalNotice::id)
                .containsExactly(first.id());
    }

    @Test
    void openNoticesAreScopedToTheExactChargeAndUnitAndExcludeTerminalStates() {
        OperationalNotice pendingPayment = paymentNotice("charge-open", "unit-open", NOW);
        OperationalNotice claimedCorrection = OperationalNotice.correctionRequested(
                "briefing-open", 1, "charge-open", "unit-open", "conversation-1", "contact-1",
                "DECOR_INTERIORES", "Decor Interiores", "Sala", NOW.plusSeconds(1));
        OperationalNotice otherCharge = paymentNotice("charge-other", "unit-open", NOW.plusSeconds(2));
        gateway.insertIfAbsent(pendingPayment);
        gateway.insertIfAbsent(claimedCorrection);
        gateway.insertIfAbsent(otherCharge);

        assertThat(gateway.claim(claimedCorrection.id(), 0, "claim-open", NOW, LEASE))
                .hasValueSatisfying(notice -> {
                    assertThat(notice.status()).isEqualTo(NoticeStatus.CLAIMED);
                    assertThat(notice.claimId()).isEqualTo("claim-open");
                });

        assertThat(gateway.findOpenByChargeAndUnit("charge-open", "unit-open"))
                .extracting(OperationalNotice::id)
                .containsExactly(pendingPayment.id(), claimedCorrection.id());
        assertThat(gateway.findOpenByChargeAndUnit("charge-other", "unit-open"))
                .extracting(OperationalNotice::id)
                .containsExactly(otherCharge.id());

        assertThat(gateway.findOpenByChargeAndUnit(null, "unit-open")).isEmpty();
        assertThat(gateway.findOpenByChargeAndUnit("charge-open", null)).isEmpty();
        assertThat(gateway.findOpenByChargeAndUnit("  ", "unit-open")).isEmpty();
        assertThat(gateway.findOpenByChargeAndUnit("charge-open", "   ")).isEmpty();
        assertThat(gateway.findOpenByChargeAndUnit("charge-open", "unit-missing")).isEmpty();

        assertThat(gateway.findPending()).extracting(OperationalNotice::id)
                .containsExactly(pendingPayment.id(), otherCharge.id());
    }

    @Test
    void claimIsVersionGuardedAndTheSendClearsTheClaimWithTheProviderReceipt() {
        OperationalNotice notice = paymentNotice("charge-send", "unit-send", NOW);
        gateway.insertIfAbsent(notice);

        assertThat(gateway.claim("notice:paid:missing:unit", 0, "claim-x", NOW, LEASE)).isEmpty();
        assertThat(gateway.claim(notice.id(), 7, "claim-stale", NOW, LEASE)).isEmpty();
        assertThat(gateway.claim(notice.id(), 0, "claim-1", NOW, LEASE))
                .hasValueSatisfying(claimed -> {
                    assertThat(claimed.status()).isEqualTo(NoticeStatus.CLAIMED);
                    assertThat(claimed.claimId()).isEqualTo("claim-1");
                    assertThat(claimed.claimedAt()).isEqualTo(NOW);
                    assertThat(claimed.claimExpiresAt()).isEqualTo(LEASE);
                    assertThat(claimed.lastAttemptAt()).isEqualTo(NOW);
                    assertThat(claimed.blockedReason()).isNull();
                    assertThat(claimed.version()).isEqualTo(1);
                });
        assertThat(gateway.claim(notice.id(), 0, "claim-again", NOW, LEASE)).isEmpty();
        assertThat(gateway.claim(notice.id(), 1, "claim-again", NOW, LEASE)).isEmpty();

        assertThat(gateway.markSending(notice.id(), "claim-other", "FREE_TEXT", NOW.plusSeconds(2)))
                .isEmpty();
        assertThat(gateway.markSending(notice.id(), "claim-1", "FREE_TEXT", NOW.plusSeconds(2)))
                .hasValueSatisfying(sending -> {
                    assertThat(sending.status()).isEqualTo(NoticeStatus.SENDING);
                    assertThat(sending.deliveryMode()).isEqualTo("FREE_TEXT");
                    assertThat(sending.attemptCount()).isEqualTo(1);
                    assertThat(sending.claimExpiresAt()).isNull();
                    assertThat(sending.version()).isEqualTo(2);
                });

        assertThat(gateway.markSent(notice.id(), "claim-other", "wamid-other", NOW.plusSeconds(3)))
                .isEmpty();
        assertThat(gateway.markSent(notice.id(), "claim-1", "wamid-1", NOW.plusSeconds(3)))
                .hasValueSatisfying(sent -> {
                    assertThat(sent.status()).isEqualTo(NoticeStatus.SENT);
                    assertThat(sent.providerMessageId()).isEqualTo("wamid-1");
                    assertThat(sent.sentAt()).isEqualTo(NOW.plusSeconds(3));
                    assertThat(sent.claimId()).isNull();
                    assertThat(sent.claimedAt()).isNull();
                    assertThat(sent.version()).isEqualTo(3);
                });

        assertThat(gateway.findPending()).isEmpty();
        assertThat(gateway.claim(notice.id(), 3, "claim-late", NOW, LEASE)).isEmpty();
    }

    @Test
    void rejectedDeliveryReturnsToPendingAndIsClaimedAgainForTheRetry() {
        OperationalNotice notice = paymentNotice("charge-retry", "unit-retry", NOW);
        gateway.insertIfAbsent(notice);
        gateway.claim(notice.id(), 0, "claim-retry-1", NOW, LEASE);
        gateway.markSending(notice.id(), "claim-retry-1", "TEMPLATE", NOW.plusSeconds(1));

        assertThat(gateway.markRejected(notice.id(), "claim-retry-1", "PROVIDER_REJECTED",
                NOW.plusSeconds(2))).hasValueSatisfying(rejected -> {
            assertThat(rejected.status()).isEqualTo(NoticeStatus.PENDING);
            assertThat(rejected.blockedReason()).isEqualTo("DELIVERY_REJECTED");
            assertThat(rejected.failureCode()).isEqualTo("PROVIDER_REJECTED");
            assertThat(rejected.claimId()).isNull();
            assertThat(rejected.claimedAt()).isNull();
            assertThat(rejected.attemptCount()).isEqualTo(1);
            assertThat(rejected.version()).isEqualTo(3);
        });
        assertThat(gateway.markRejected(notice.id(), "claim-retry-1", "AGAIN", NOW.plusSeconds(2)))
                .isEmpty();
        assertThat(gateway.findPending()).extracting(OperationalNotice::id)
                .containsExactly(notice.id());

        assertThat(gateway.claim(notice.id(), 3, "claim-retry-2", NOW.plusSeconds(3), LEASE))
                .hasValueSatisfying(claimed -> {
                    assertThat(claimed.blockedReason()).isNull();
                    assertThat(claimed.version()).isEqualTo(4);
                });
        assertThat(gateway.markSending(notice.id(), "claim-retry-2", "TEMPLATE",
                NOW.plusSeconds(4))).hasValueSatisfying(sending -> {
            assertThat(sending.attemptCount()).isEqualTo(2);
            assertThat(sending.failureCode()).isNull();
            assertThat(sending.version()).isEqualTo(5);
        });
        assertThat(gateway.markSent(notice.id(), "claim-retry-2", "wamid-retry",
                NOW.plusSeconds(5))).hasValueSatisfying(sent -> {
            assertThat(sent.status()).isEqualTo(NoticeStatus.SENT);
            assertThat(sent.attemptCount()).isEqualTo(2);
            assertThat(sent.providerMessageId()).isEqualTo("wamid-retry");
            assertThat(sent.version()).isEqualTo(6);
        });
    }

    @Test
    void anUncertainSendStaysUnknownUntilAnOperatorResolvesItEitherWay() {
        OperationalNotice acceptedLater = paymentNotice("charge-unknown-a", "unit-unknown", NOW);
        OperationalNotice cancelledLater = paymentNotice("charge-unknown-b", "unit-unknown",
                NOW.plusSeconds(1));
        gateway.insertIfAbsent(acceptedLater);
        gateway.insertIfAbsent(cancelledLater);

        for (OperationalNotice notice : List.of(acceptedLater, cancelledLater)) {
            gateway.claim(notice.id(), 0, "claim-" + notice.chargeId(), NOW, LEASE);
            gateway.markSending(notice.id(), "claim-" + notice.chargeId(), "FREE_TEXT",
                    NOW.plusSeconds(2));
            assertThat(gateway.markUnknown(notice.id(), "claim-" + notice.chargeId(), "TIMEOUT",
                    NOW.plusSeconds(3))).hasValueSatisfying(unknown -> {
                assertThat(unknown.status()).isEqualTo(NoticeStatus.UNKNOWN);
                assertThat(unknown.blockedReason()).isEqualTo("DELIVERY_UNKNOWN");
                assertThat(unknown.failureCode()).isEqualTo("TIMEOUT");
                assertThat(unknown.claimId()).isNull();
                assertThat(unknown.version()).isEqualTo(3);
            });
        }

        assertThat(gateway.markUnknown(acceptedLater.id(), "claim-late", "AGAIN", NOW)).isEmpty();
        assertThat(gateway.resolveUnknown(acceptedLater.id(), 2, true, "wamid-late", NOW)).isEmpty();
        assertThat(gateway.resolveUnknown(acceptedLater.id(), 3, true, "wamid-resolved",
                NOW.plusSeconds(4))).hasValueSatisfying(resolved -> {
            assertThat(resolved.status()).isEqualTo(NoticeStatus.SENT);
            assertThat(resolved.providerMessageId()).isEqualTo("wamid-resolved");
            assertThat(resolved.sentAt()).isEqualTo(NOW.plusSeconds(4));
            assertThat(resolved.failureCode()).isNull();
            assertThat(resolved.blockedReason()).isNull();
            assertThat(resolved.version()).isEqualTo(4);
        });

        assertThat(gateway.resolveUnknown(cancelledLater.id(), 3, false, "ignored",
                NOW.plusSeconds(5))).hasValueSatisfying(resolved -> {
            assertThat(resolved.status()).isEqualTo(NoticeStatus.CANCELLED);
            assertThat(resolved.providerMessageId()).isNull();
            assertThat(resolved.sentAt()).isNull();
            assertThat(resolved.blockedReason()).isEqualTo("OPERATOR_CANCELLED");
            assertThat(resolved.failureCode()).isNull();
            assertThat(resolved.version()).isEqualTo(4);
        });

        assertThat(gateway.resolveUnknown(acceptedLater.id(), 4, true, "again", NOW)).isEmpty();
    }

    @Test
    void claimsAreReleasedOnlyAfterTheLeaseExpiresOrCanBeAbandonedByTheirOwner() {
        OperationalNotice expired = paymentNotice("charge-lease", "unit-lease", NOW);
        OperationalNotice abandonedPending = paymentNotice("charge-abandon", "unit-lease",
                NOW.plusSeconds(1));
        OperationalNotice abandonedSending = paymentNotice("charge-abandon-sending", "unit-lease",
                NOW.plusSeconds(2));
        gateway.insertIfAbsent(expired);
        gateway.insertIfAbsent(abandonedPending);
        gateway.insertIfAbsent(abandonedSending);

        gateway.claim(expired.id(), 0, "claim-lease", NOW, LEASE);
        gateway.claim(abandonedPending.id(), 0, "claim-abandon", NOW, LEASE);
        gateway.claim(abandonedSending.id(), 0, "claim-abandon-sending", NOW, LEASE);
        gateway.markSending(abandonedSending.id(), "claim-abandon-sending", "FREE_TEXT",
                NOW.plusSeconds(3));

        assertThat(gateway.findClaimedExpired(NOW)).isEmpty();
        assertThat(gateway.findClaimedExpired(LEASE)).extracting(OperationalNotice::id)
                .containsExactly(expired.id(), abandonedPending.id());
        assertThat(gateway.releaseExpiredClaim(expired.id(), NOW)).isEmpty();

        assertThat(gateway.releaseExpiredClaim(expired.id(), LEASE)).hasValueSatisfying(released -> {
            assertThat(released.status()).isEqualTo(NoticeStatus.PENDING);
            assertThat(released.blockedReason()).isEqualTo("CLAIM_EXPIRED");
            assertThat(released.claimId()).isNull();
            assertThat(released.claimedAt()).isNull();
            assertThat(released.claimExpiresAt()).isNull();
            assertThat(released.version()).isEqualTo(2);
        });
        assertThat(gateway.releaseExpiredClaim(expired.id(), LEASE)).isEmpty();

        assertThat(gateway.abandonClaim(abandonedPending.id(), "claim-wrong", "GAVE_UP", NOW))
                .isEmpty();
        assertThat(gateway.abandonClaim(abandonedPending.id(), "claim-abandon", "GAVE_UP",
                NOW.plusSeconds(4))).hasValueSatisfying(abandoned -> {
            assertThat(abandoned.status()).isEqualTo(NoticeStatus.PENDING);
            assertThat(abandoned.blockedReason()).isEqualTo("GAVE_UP");
            assertThat(abandoned.claimId()).isNull();
            assertThat(abandoned.version()).isEqualTo(2);
        });
        assertThat(gateway.abandonClaim(abandonedSending.id(), "claim-abandon-sending",
                "UNCERTAIN_BEFORE_CALL", NOW.plusSeconds(5))).hasValueSatisfying(abandoned -> {
            assertThat(abandoned.status()).isEqualTo(NoticeStatus.PENDING);
            assertThat(abandoned.deliveryMode()).isEqualTo("FREE_TEXT");
            assertThat(abandoned.version()).isEqualTo(3);
        });
        assertThat(gateway.findClaimedExpired(LEASE)).isEmpty();
    }

    @Test
    void suppressKeepsTheQueueEntryWhileCancelIsVersionAndStatusGuarded() {
        OperationalNotice suppressedAndCancelled = paymentNotice("charge-suppress", "unit-suppress",
                NOW);
        OperationalNotice sendingCancelled = paymentNotice("charge-sending-cancel", "unit-suppress",
                NOW.plusSeconds(1));
        OperationalNotice pendingCancelled = paymentNotice("charge-pending-cancel", "unit-suppress",
                NOW.plusSeconds(2));
        gateway.insertIfAbsent(suppressedAndCancelled);
        gateway.insertIfAbsent(sendingCancelled);
        gateway.insertIfAbsent(pendingCancelled);

        assertThat(gateway.suppress(suppressedAndCancelled.id(), 9, "STALE", NOW)).isEmpty();
        assertThat(gateway.suppress(suppressedAndCancelled.id(), 0, "CUSTOMER_WINDOW_CLOSED",
                NOW.plusSeconds(1))).hasValueSatisfying(suppressed -> {
            assertThat(suppressed.status()).isEqualTo(NoticeStatus.PENDING);
            assertThat(suppressed.blockedReason()).isEqualTo("CUSTOMER_WINDOW_CLOSED");
            assertThat(suppressed.version()).isEqualTo(1);
        });
        assertThat(gateway.suppress(suppressedAndCancelled.id(), 0, "STALE", NOW)).isEmpty();

        assertThat(gateway.claim(suppressedAndCancelled.id(), 1, "claim-suppress", NOW, LEASE))
                .hasValueSatisfying(claimed -> assertThat(claimed.blockedReason()).isNull());
        assertThat(gateway.cancel(suppressedAndCancelled.id(), 1, "STALE", NOW)).isEmpty();
        assertThat(gateway.cancel(suppressedAndCancelled.id(), 2, "CUSTOMER_REQUESTED",
                NOW.plusSeconds(2))).hasValueSatisfying(cancelled -> {
            assertThat(cancelled.status()).isEqualTo(NoticeStatus.CANCELLED);
            assertThat(cancelled.blockedReason()).isEqualTo("CUSTOMER_REQUESTED");
            assertThat(cancelled.claimId()).isNull();
            assertThat(cancelled.version()).isEqualTo(3);
        });
        assertThat(gateway.cancel(suppressedAndCancelled.id(), 3, "AGAIN", NOW)).isEmpty();

        gateway.claim(sendingCancelled.id(), 0, "claim-sending-cancel", NOW, LEASE);
        gateway.markSending(sendingCancelled.id(), "claim-sending-cancel", "TEMPLATE",
                NOW.plusSeconds(3));
        assertThat(gateway.cancel(sendingCancelled.id(), 2, "OPERATOR_CANCELLED",
                NOW.plusSeconds(4))).hasValueSatisfying(cancelled -> {
            assertThat(cancelled.status()).isEqualTo(NoticeStatus.CANCELLED);
            assertThat(cancelled.blockedReason()).isEqualTo("OPERATOR_CANCELLED");
            assertThat(cancelled.claimId()).isNull();
            assertThat(cancelled.version()).isEqualTo(3);
        });

        assertThat(gateway.cancel(pendingCancelled.id(), 0, "DUPLICATE",
                NOW.plusSeconds(5))).hasValueSatisfying(cancelled -> {
            assertThat(cancelled.status()).isEqualTo(NoticeStatus.CANCELLED);
            assertThat(cancelled.version()).isEqualTo(1);
        });
        assertThat(gateway.findPending()).isEmpty();
    }

    @Test
    void onlyStaleSendingNoticesAreFoundAndExpiredAsUncertain() {
        OperationalNotice stale = paymentNotice("charge-stale", "unit-stale", NOW);
        OperationalNotice fresh = paymentNotice("charge-fresh", "unit-stale", NOW.plusSeconds(1));
        OperationalNotice pending = paymentNotice("charge-pending", "unit-stale",
                NOW.plusSeconds(2));
        gateway.insertIfAbsent(stale);
        gateway.insertIfAbsent(fresh);
        gateway.insertIfAbsent(pending);

        gateway.claim(stale.id(), 0, "claim-stale", NOW, LEASE);
        gateway.markSending(stale.id(), "claim-stale", "FREE_TEXT", NOW);
        gateway.claim(fresh.id(), 0, "claim-fresh", NOW.plusSeconds(60), LEASE.plusSeconds(60));
        gateway.markSending(fresh.id(), "claim-fresh", "FREE_TEXT", NOW.plusSeconds(60));

        assertThat(gateway.findSendingOlderThan(NOW.minusSeconds(1))).isEmpty();
        assertThat(gateway.findSendingOlderThan(NOW.plusSeconds(30)))
                .extracting(OperationalNotice::id)
                .containsExactly(stale.id());

        assertThat(gateway.expireUncertainSending(stale.id(), NOW.plusSeconds(90)))
                .hasValueSatisfying(unknown -> {
                    assertThat(unknown.status()).isEqualTo(NoticeStatus.UNKNOWN);
                    assertThat(unknown.blockedReason()).isEqualTo("DELIVERY_UNKNOWN");
                    assertThat(unknown.failureCode()).isEqualTo("DELIVERY_UNCERTAIN");
                    assertThat(unknown.claimId()).isNull();
                    assertThat(unknown.attemptCount()).isEqualTo(1);
                    assertThat(unknown.version()).isEqualTo(3);
                });
        assertThat(gateway.expireUncertainSending(pending.id(), NOW.plusSeconds(120))).isEmpty();
        assertThat(gateway.expireUncertainSending("notice:paid:missing:unit", NOW)).isEmpty();
        assertThat(gateway.findSendingOlderThan(NOW.plusSeconds(30))).isEmpty();

        assertThat(gateway.expireUncertainSending(fresh.id(), NOW.plusSeconds(120)))
                .hasValueSatisfying(unknown -> {
                    assertThat(unknown.status()).isEqualTo(NoticeStatus.UNKNOWN);
                    assertThat(unknown.failureCode()).isEqualTo("DELIVERY_UNCERTAIN");
                    assertThat(unknown.version()).isEqualTo(3);
                });
        assertThat(gateway.findSendingOlderThan(NOW.plusSeconds(120))).isEmpty();
    }

    private static OperationalNotice paymentNotice(String chargeId, String unitId, Instant createdAt) {
        return OperationalNotice.paymentApproved(chargeId, unitId, "conversation-1", "contact-1",
                "DECOR_INTERIORES", "Decor Interiores", "Sala", createdAt);
    }
}
