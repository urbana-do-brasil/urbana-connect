package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.port.out.FiscalFormGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FiscalFormServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private final FiscalDataService fiscalData = mock(FiscalDataService.class);
    private final Store store = new Store();
    private final FiscalFormService service = new FiscalFormService(store, fiscalData,
            Clock.fixed(NOW, ZoneOffset.UTC), "", java.time.Duration.ofHours(1), "test-secret");

    @Test
    void issuesAnOpaqueLinkAndNeverStoresTheRawToken() {
        FiscalFormService.Link link = service.open("contact-1", "conversation-1");

        assertThat(link.pagePath()).isEqualTo("/pagamento/dados-fiscais/" + link.token());
        assertThat(store.values()).hasSize(1);
        assertThat(store.values().iterator().next().tokenHash()).doesNotContain(link.token());
        assertThat(service.view(link.token()).status()).isEqualTo("PENDING");
    }

    @Test
    void orderScopedLinkBindsOrderIdAndRevisionAndRejectsPartialScope() {
        FiscalFormService.Link link = service.open("contact-1", "conversation-1", "order-1", 2L);

        FiscalFormRequest saved = store.values().iterator().next();
        assertThat(saved.orderId()).isEqualTo("order-1");
        assertThat(saved.orderRevision()).isEqualTo(2L);
        assertThat(service.view(link.token()).pixCheckout()).isTrue();
        assertThatThrownBy(() -> service.open("contact-1", "conversation-1", "order-1", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.open("contact-1", "conversation-1", " ", 2L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("deprecation")
    void legacyRevisionOnlyLinkIsIssuedWithoutOrderIdAndRemainsAmbiguous() {
        FiscalFormService.Link link = service.open("contact-1", "conversation-1", 2L);

        FiscalFormRequest saved = store.values().iterator().next();
        assertThat(saved.orderRevision()).isEqualTo(2L);
        assertThat(saved.orderId()).isNull();
        assertThat(saved.hasOrderScope()).isTrue();
        assertThat(service.view(link.token()).pixCheckout()).isTrue();
    }

    @Test
    void rejectsThePrivatePageWithoutTheCodeDeliveredInTheConversation() {
        FiscalFormService.Link link = service.open("contact-1", "conversation-1");
        String wrong = link.verificationCode().equals("000000") ? "111111" : "000000";

        assertThatThrownBy(() -> service.submit(link.token(), wrong, input()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("verification code");
    }

    @Test
    void acceptsTheFiscalBlockOnlyOnceAndReturnsOnlyTheMaskedDocument() {
        FiscalFormService.Link link = service.open("contact-1", "conversation-1");
        FiscalProfile profile = FiscalProfile.create("fiscal-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                new FiscalAddress("01310000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW);
        when(fiscalData.submit(any(), any())).thenReturn(new FiscalDataResult(profile, false));

        FiscalFormService.Receipt receipt = service.submit(link.token(), link.verificationCode(), input());

        assertThat(receipt.status()).isEqualTo("RECORDED");
        assertThat(receipt.taxIdMasked()).isEqualTo("529.***.***-25");
        assertThat(service.view(link.token()).status()).isEqualTo("USED");
        assertThatThrownBy(() -> service.submit(link.token(), link.verificationCode(), input()))
                .isInstanceOf(IllegalStateException.class);
    }

    private static FiscalDataInput input() {
        return new FiscalDataInput(FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725",
                "ana@example.com", "01310000", "Av. Paulista", "150", null, "Bela Vista",
                "São Paulo", "SP", "Brasil");
    }

    private static final class Store implements FiscalFormGateway {
        private final Map<String, FiscalFormRequest> values = new HashMap<>();

        @Override
        public FiscalFormRequest save(FiscalFormRequest request) {
            values.put(request.id(), request);
            return request;
        }

        @Override
        public Optional<FiscalFormRequest> findByTokenHash(String tokenHash) {
            return values.values().stream().filter(value -> value.tokenHash().equals(tokenHash)).findFirst();
        }

        @Override
        public FiscalFormRequest markUsed(FiscalFormRequest request) {
            values.put(request.id(), request);
            return request;
        }

        private java.util.Collection<FiscalFormRequest> values() {
            return values.values();
        }
    }

    @Test
    void reviewKeepsTheSameLinkPendingWithItsMethodUntilSuccessOrExpiry() {
        var link = service.open("contact-1", "conversation-1", "order-1", 2L, PaymentMethod.PIX);
        FiscalProfile profile = mock(FiscalProfile.class);
        when(profile.personType()).thenReturn(FiscalPersonType.INDIVIDUAL);
        when(fiscalData.submit(any(), any()))
                .thenThrow(new FiscalReviewRequiredException("review"))
                .thenReturn(new FiscalDataResult(profile, true));
        String token = link.token();
        String code = link.verificationCode();
        FiscalDataInput input = input();
        assertThatThrownBy(() -> service.submit(token, code, input))
                .isInstanceOf(FiscalReviewRequiredException.class);
        assertThat(service.view(token).status()).isEqualTo("PENDING");
        FiscalFormService later = new FiscalFormService(store, fiscalData,
                Clock.fixed(link.expiresAt(), ZoneOffset.UTC), "", java.time.Duration.ofHours(1), "test-secret");
        assertThatThrownBy(() -> later.verify(token, code))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.submit(token, code, input).status()).isEqualTo("ALREADY_RECORDED");
        assertThat(service.verify(link.token(), link.verificationCode()).paymentMethod()).isEqualTo(PaymentMethod.PIX);
        assertThat(service.view(link.token()).status()).isEqualTo("USED");
    }
}
