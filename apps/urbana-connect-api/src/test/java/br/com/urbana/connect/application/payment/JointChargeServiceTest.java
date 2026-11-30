package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.payment.asaas.DisabledAsaasPaymentGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JointChargeServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void defaultOffConfigurationCannotCreateAJointCharge() {
        JointChargeService service = new JointChargeService(new PaymentProperties(),
                mock(ReceptionConversationGateway.class), mock(TermsConsentAuditGateway.class),
                new CommercialPolicyService(), mock(JointChargeGateway.class),
                new DisabledAsaasPaymentGateway(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(service.enabled()).isFalse();
        assertThatThrownBy(() -> service.createOrResume(
                ReceptionConversation.start("conversation-1", "contact-1", NOW),
                List.of("terms-a", "terms-b"), "PIX", NOW))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("disabled");
    }

    @Test
    void cardRequiresTheSameIndividualAcceptanceAsPix() {
        PaymentProperties properties = new PaymentProperties();
        properties.getAsaas().setEnabled(true);
        properties.getAsaas().setCustomerId("cus_test");
        properties.getAsaas().setApiKey("test-key");
        AsaasPaymentGateway gateway = mock(AsaasPaymentGateway.class);
        when(gateway.available()).thenReturn(true);
        JointChargeService service = new JointChargeService(properties,
                mock(ReceptionConversationGateway.class), mock(TermsConsentAuditGateway.class),
                new CommercialPolicyService(), mock(JointChargeGateway.class), gateway,
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(service.enabled()).isTrue();
        assertThatThrownBy(() -> service.createOrResume(
                ReceptionConversation.start("conversation-1", "contact-1", NOW),
                List.of("terms-a", "terms-b"), "CARD", NOW))
                .isInstanceOf(TermsNotAcceptedException.class)
                .hasMessageContaining("evidence is missing");
    }
}
