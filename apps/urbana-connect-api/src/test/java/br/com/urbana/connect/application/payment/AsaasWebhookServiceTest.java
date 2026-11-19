package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AsaasWebhookServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void retriesAfterAnOwnershipRaceAndPreservesHumanHandoffAndResumeState() {
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "contact-1", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW.plusSeconds(1))
                .selectService("DECOR_INTERIORES", NOW.plusSeconds(2))
                .presentTerms(NOW.plusSeconds(3))
                .activateTermsConsent("terms-1", NOW.plusSeconds(4))
                .acceptTerms(NOW.plusSeconds(5))
                .prepareProviderPayment(NOW.plusSeconds(6))
                .requestHumanHandoff("cliente pediu a arquiteta", NOW.plusSeconds(7))
                .beginResume("resume-1", "idem-1", "sha256:abc", 1, NOW.plusSeconds(8));
        ReceptionConversation raced = human.markResumeDeciding(NOW.plusSeconds(9));
        RacingConversationGateway conversationGateway = new RacingConversationGateway(human, raced);

        PaymentCharge charge = PaymentCharge.pendingCreation("charge-1", human.id(), human.contactId(),
                        human.contractingUnitId(), human.selectedService(), "terms-1",
                        "https://fixtures.urbana.local/terms/decor-interiores", new BigDecimal("400.00"),
                        "hash", "asaas-pix:conversation-1:terms-1:400.00", NOW)
                .activate(new AsaasPixCharge("pay_1", "PENDING", "https://sandbox.asaas.com/i/pay_1",
                        "PIX", null, null), NOW);

        PaymentEventGateway events = mock(PaymentEventGateway.class);
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true);
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("pay_1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(anyString(), anyString(), any(Instant.class))).thenReturn(true);
        BriefingReleaseNoticeGateway notices = mock(BriefingReleaseNoticeGateway.class);
        when(notices.recordIfAbsent(any(BriefingReleaseNotice.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AsaasWebhookService service = new AsaasWebhookService(events, charges, conversationGateway,
                new CommercialPolicyService(), notices, Clock.fixed(NOW.plusSeconds(20), ZoneOffset.UTC));

        AsaasWebhookService.Result result = service.process(new AsaasWebhookEvent("evt-1",
                "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment("pay_1", "cus_test",
                new BigDecimal("400.00"), "PIX", "RECEIVED", charge.id(), false)), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(conversationGateway.saveAttempts).isEqualTo(2);
        assertThat(conversationGateway.current.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversationGateway.current.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(conversationGateway.current.handoffReason()).isEqualTo("cliente pediu a arquiteta");
        assertThat(conversationGateway.current.resumeStatus()).isEqualTo(ResumeStatus.DECIDING);
        assertThat(conversationGateway.current.resumeId()).isEqualTo("resume-1");
    }

    private static final class RacingConversationGateway implements ReceptionConversationGateway {
        private ReceptionConversation current;
        private final ReceptionConversation raced;
        private int saveAttempts;

        private RacingConversationGateway(ReceptionConversation current, ReceptionConversation raced) {
            this.current = current;
            this.raced = raced;
        }

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.of(current);
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            current = conversation;
            return current;
        }

        @Override
        public ReceptionConversation saveExpected(ReceptionConversation conversation, long expectedVersion) {
            saveAttempts++;
            if (saveAttempts == 1) {
                current = raced;
                throw new IllegalStateException("reception conversation changed concurrently");
            }
            if (conversation.version() != expectedVersion + 1) {
                throw new IllegalArgumentException("conversation version does not follow expected version");
            }
            current = conversation;
            return current;
        }
    }
}
