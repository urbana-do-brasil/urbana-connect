package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.infrastructure.payment.asaas.DisabledAsaasPaymentGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class PixCheckoutServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void defaultOffConfigurationCannotCreateACharge() {
        PixCheckoutService service = new PixCheckoutService(new PaymentProperties(),
                mock(ReceptionConversationGateway.class), mock(TermsAcceptanceUseCase.class),
                new CommercialPolicyService(), mock(PaymentChargeGateway.class),
                mock(BriefingReleaseNoticeGateway.class), new DisabledAsaasPaymentGateway(),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(service.enabled()).isFalse();
        assertThatThrownBy(() -> service.createOrResume(
                ReceptionConversation.start("conversation-1", "contact-1", NOW), "PIX", NOW))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("disabled");
    }
}
