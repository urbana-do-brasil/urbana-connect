package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;
import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.funds.model.AiFundsProviderUnavailableException;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * Application/API seam for T11: durable account-credit monitoring and alert
 * idempotency. Mongo is isolated; the OpenRouter account boundary is a fake.
 */
@SpringBootTest(properties = {
        "urbana.ai-funds.enabled=true",
        "urbana.ai-funds.scheduler-enabled=false",
        "urbana.ai-funds.management-api-key=test-management-key",
        "urbana.ai-funds.base-url=https://openrouter.invalid/api/v1",
        "urbana.ai-funds.alert-recipients=responsavel@test.local,ceo@test.local"
})
@Testcontainers
class AiFundsMonitoringIntegrationTest {
    private static final Instant NOVEMBER_19 = Instant.parse("2026-11-19T12:00:00Z");
    private static final Instant NOVEMBER_20 = Instant.parse("2026-11-20T12:00:00Z");
    private static final Instant DECEMBER_01 = Instant.parse("2026-12-01T00:05:00Z");
    private static final Instant DECEMBER_02 = Instant.parse("2026-12-02T00:05:00Z");

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("ai-funds-monitor"));
    }

    @Autowired
    private AiFundsMonitorService monitor;

    @Autowired
    private AiFundsAlertNotifier alertNotifier;

    @Autowired
    private RecordingAiFundsAlertEmailGateway emails;

    @Autowired
    private MutableClock clock;

    @Autowired
    private MongoTemplate mongoTemplate;

    @MockitoBean
    private AiFundsBalanceGateway provider;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "ai_funds_state");
        mongoTemplate.remove(new Query(), "ai_funds_alerts");
        emails.clear();
        clock.set(NOVEMBER_19);
        reset(provider);
    }

    @Test
    void oneDollarIsTheInclusiveLowThresholdAndAnythingAboveItRemainsQuiet() {
        observe("100.00", "98.99");
        assertThat(emails.sent()).isEmpty();

        observe("100.00", "99.00");
        assertThat(emails.sent()).hasSize(1);
        assertThat(emails.sent().getFirst().subject()).containsIgnoringCase("baixo");

        observe("100.00", "99.00");
        assertThat(emails.sent()).hasSize(1);
    }

    @Test
    void warnsResponsibleAndCeoAtLowBalanceAndAgainOnlyWhenExhaustedInTheSameRechargeCycle() {
        observe("100.00", "99.50");

        assertThat(status().remainingUsd()).isEqualByComparingTo("0.50");
        assertThat(status().exhausted()).isFalse();
        assertThat(emails.sent()).singleElement().satisfies(email -> {
            assertThat(email.recipients()).containsExactly("responsavel@test.local", "ceo@test.local");
            assertThat(email.subject()).containsIgnoringCase("saldo").containsIgnoringCase("baixo");
            assertThat(email.body()).contains("0.50", "Ciclo de recarga: 1");
            assertThat(email.body()).doesNotContain("test-management-key", "5511999999999");
        });

        observe("100.00", "99.50");
        observe("100.00", "99.80");
        assertThat(emails.sent()).hasSize(1);

        observe("100.00", "100.00");
        assertThat(status().exhausted()).isTrue();
        assertThat(emails.sent()).hasSize(2);
        assertThat(emails.sent().get(1).subject()).containsIgnoringCase("esgotado");
        assertThat(emails.sent().get(1).body())
                .containsIgnoringCase("recarga")
                .doesNotContain("test-management-key");

        observe("100.00", "100.00");
        assertThat(emails.sent()).hasSize(2);
    }

    @Test
    void aManualRechargeStartsANewCycleAndLetsTheSameThresholdsAlertAgain() {
        observe("100.00", "100.00");
        assertThat(emails.sent()).hasSize(1);
        assertThat(status().cycle()).isEqualTo(1L);

        observe("110.00", "100.00");
        assertThat(status().exhausted()).isFalse();
        assertThat(status().cycle()).isEqualTo(2L);
        assertThat(emails.sent()).hasSize(1);

        observe("110.00", "109.50");
        assertThat(emails.sent()).hasSize(2);
        assertThat(emails.sent().get(1).subject()).containsIgnoringCase("baixo");

        observe("110.00", "110.00");
        assertThat(emails.sent()).hasSize(3);
        assertThat(emails.sent().get(2).subject()).containsIgnoringCase("esgotado");
    }

    @Test
    void anAlreadyExhaustedFirstObservationSendsTheExhaustedNoticeWithoutADoubleLowNotice() {
        observe("100.00", "100.00");

        assertThat(emails.sent()).singleElement().satisfies(email ->
                assertThat(email.subject()).containsIgnoringCase("esgotado"));
        assertThat(status().lowAlertSent()).isTrue();
        assertThat(status().exhaustedAlertSent()).isTrue();
    }

    @Test
    void monthlyUsageComesFromCumulativeAccountUsageAndRestartsAtTheUtcMonthBoundary() {
        clock.set(NOVEMBER_19);
        observe("100.00", "10.00");
        assertThat(status().monthlyUsageUsd()).isEqualByComparingTo("0");
        assertThat(status().usageMonth()).isEqualTo("2026-11");

        clock.set(NOVEMBER_20);
        observe("100.00", "13.00");
        assertThat(status().monthlyUsageUsd()).isEqualByComparingTo("3.00");

        clock.set(DECEMBER_01);
        observe("100.00", "15.00");
        assertThat(status().usageMonth()).isEqualTo("2026-12");
        assertThat(status().monthlyUsageUsd()).isEqualByComparingTo("2.00");

        clock.set(DECEMBER_02);
        observe("100.00", "16.50");
        assertThat(status().monthlyUsageUsd()).isEqualByComparingTo("3.50");
    }

    @Test
    void aProviderFailurePreservesTheLastDurableStateWithoutReopeningPaidWork() {
        observe("100.00", "100.00");
        int sentBeforeFailure = emails.sent().size();

        when(provider.fetch()).thenThrow(new AiFundsProviderUnavailableException(503));

        assertThat(monitor.pollOnce()).isPresent();
        assertThat(status().exhausted()).isTrue();
        assertThat(emails.sent()).hasSize(sentBeforeFailure);
    }

    @Test
    void theDurableAlertOutboxPreventsASecondDeliveryOfTheSameCycleNotice() {
        AiFundsAlert alert = AiFundsAlert.low(7L, new BigDecimal("0.50"),
                new BigDecimal("12.00"), NOVEMBER_19);

        assertThat(alertNotifier.notifyIfAbsent(alert)).isTrue();
        assertThat(alertNotifier.notifyIfAbsent(alert)).isFalse();
        assertThat(emails.sent()).hasSize(1);
    }

    private void observe(String totalCredits, String totalUsage) {
        when(provider.fetch()).thenReturn(new AiFundsBalance(
                new BigDecimal(totalCredits), new BigDecimal(totalUsage), clock.instant()));
        monitor.pollOnce();
    }

    private AiFundsStatus status() {
        return monitor.status().orElseThrow();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestWiring {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOVEMBER_19, ZoneOffset.UTC);
        }

        @Bean
        @Primary
        RecordingAiFundsAlertEmailGateway recordingAiFundsAlertEmailGateway() {
            return new RecordingAiFundsAlertEmailGateway();
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    static final class RecordingAiFundsAlertEmailGateway implements AiFundsAlertEmailGateway {
        private final List<AiFundsAlertEmail> sent = new ArrayList<>();

        @Override
        public void send(AiFundsAlertEmail email) {
            sent.add(email);
        }

        List<AiFundsAlertEmail> sent() {
            return sent;
        }

        void clear() {
            sent.clear();
        }
    }
}
