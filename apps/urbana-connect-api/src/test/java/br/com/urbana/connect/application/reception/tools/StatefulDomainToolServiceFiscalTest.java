package br.com.urbana.connect.application.reception.tools;

import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.application.reception.PrivateLinkDelivery;
import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StatefulDomainToolServiceFiscalTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String CONTACT_ID = "contact-1";

    @Test
    void opensThePrivateConsentLinkBeforeTheGeneralTerms() {
        Fixture fixture = new Fixture();
        MinorConsentRequest request = mock(MinorConsentRequest.class);
        when(request.expiresAt()).thenReturn(NOW.plusSeconds(3600));
        when(fixture.minorConsent.open(eq(CONTACT_ID), eq("conversation-1"), anyLong()))
                .thenReturn(new MinorConsentService.OpenResult(request, "raw",
                        "/consentimento-menores/raw", "https://connect.test/consentimento-menores/raw",
                        "654321"));

        Map<String, Object> result = fixture.tools.execute(DomainToolName.OPEN_MINOR_CONSENT,
                CONTACT_ID, Map.of(), fixture.context());

        assertThat(result).containsEntry("status", "PENDING")
                .doesNotContainKeys("pageUrl", "verificationCode");
        verify(fixture.privateLinks).send(any(), eq(PrivateLinkDelivery.Kind.MINOR_CONSENT),
                eq("https://connect.test/consentimento-menores/raw"), eq("654321"), eq(NOW.plusSeconds(3600)));
        verify(fixture.minorConsent).open(eq(CONTACT_ID), eq("conversation-1"), anyLong());
    }

    @Test
    void opensThePrivateFiscalFormWithoutAcceptingPersonalData() {
        Fixture fixture = new Fixture();
        when(fixture.fiscalForms.open(CONTACT_ID, "conversation-1"))
                .thenReturn(new FiscalFormService.Link("request-1", "token",
                        "/pagamento/dados-fiscais/token",
                        "https://connect.test/pagamento/dados-fiscais/token", NOW.plusSeconds(3600),
                        "123456"));

        Map<String, Object> result = fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA,
                CONTACT_ID, Map.of(), fixture.context());

        assertThat(result).containsEntry("status", "PENDING")
                .doesNotContainKeys("pageUrl", "verificationCode")
                .containsEntry("nextAction", "COMPLETE_FISCAL_FORM");
        verify(fixture.fiscalForms).open(CONTACT_ID, "conversation-1");
        verify(fixture.privateLinks).send(any(), eq(PrivateLinkDelivery.Kind.FISCAL),
                eq("https://connect.test/pagamento/dados-fiscais/token"), eq("123456"), eq(NOW.plusSeconds(3600)));
        verifyNoInteractions(fixture.fiscalData);
    }

    @Test
    void aRecordedFiscalProfileAllowsTheChargeToBeCreated() {
        Fixture fixture = new Fixture();
        when(fixture.pixCheckout.createOrResume(any(), eq("PIX"), any()))
                .thenReturn(new br.com.urbana.connect.application.payment.PixCheckoutResult(
                        "charge-1", "pay_1", "AWAITING_PAYMENT", new java.math.BigDecimal("400.00"),
                        "https://sandbox.asaas.com/i/pay_1", "000201PIX",
                        NOW.plusSeconds(3600), null, false, false, "PIX"));

        Map<String, Object> result = fixture.tools.execute(DomainToolName.PREPARE_PAYMENT,
                CONTACT_ID, Map.of("serviceType", "DECOR_INTERIORES", "method", "PIX"),
                fixture.context());

        assertThat(result).containsEntry("status", "AWAITING_PAYMENT")
                .containsEntry("paymentMethod", "PIX")
                .containsEntry("paymentUrl", "https://sandbox.asaas.com/i/pay_1");
    }

    @Test
    void privateDataCannotBeUsedToCreateAChargeBeforeItIsRecorded() {
        Fixture fixture = new Fixture();
        doThrow(new FiscalDataRequiredException("fiscal data is required"))
                .when(fixture.fiscalData).requireReady(any());

        assertThatThrownBy(() -> fixture.tools.execute(DomainToolName.PREPARE_PAYMENT, CONTACT_ID,
                Map.of("serviceType", "DECOR_INTERIORES", "method", "PIX"), fixture.context()))
                .isInstanceOfSatisfying(
                        DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> {
                            assertThat(rejection.code()).isEqualTo("FISCAL_DATA_REQUIRED");
                            assertThat(rejection.nextAction()).isEqualTo("ASK_FOR_FISCAL_DATA");
                            assertThat(rejection.missingFields()).contains("name", "taxId", "email",
                                    "postalCode");
                        });
    }

    private static Map<String, Object> fiscalArguments() {
        return Map.ofEntries(
                Map.entry("personType", "PF"),
                Map.entry("name", "Ana Souza"),
                Map.entry("taxId", "52998224725"),
                Map.entry("email", "ana@example.com"),
                Map.entry("postalCode", "01310000"),
                Map.entry("street", "Av. Paulista"),
                Map.entry("number", "150"),
                Map.entry("district", "Bela Vista"),
                Map.entry("city", "São Paulo"),
                Map.entry("state", "SP"));
    }

    private static final class Fixture {
        private final ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        private final CustomerFactGateway facts = mock(CustomerFactGateway.class);
        private final ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
        private final PixCheckoutService pixCheckout = mock(PixCheckoutService.class);
        private final FiscalDataService fiscalData = mock(FiscalDataService.class);
        private final FiscalFormService fiscalForms = mock(FiscalFormService.class);
        private final MinorConsentService minorConsent = mock(MinorConsentService.class);
        private final TermsAcceptanceUseCase termsAcceptance = mock(TermsAcceptanceUseCase.class);
        private final StatefulDomainToolService tools;

        private final PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);

        private Fixture() {
            ReceptionConversation conversation = ReceptionConversation.start("conversation-1",
                    CONTACT_ID, NOW.minusSeconds(20));
            conversation = conversation.bindContractingUnit("unit-1", "sala",
                    "environment-message-1", NOW.minusSeconds(19));
            conversation = conversation.selectService("DECOR_INTERIORES", NOW.minusSeconds(18));
            conversation = conversation.presentTerms(NOW.minusSeconds(17));
            conversation = conversation.activateTermsConsent("terms-1", NOW.minusSeconds(16));
            conversation = conversation.acceptTerms(NOW.minusSeconds(15));
            when(conversations.findByContactId(CONTACT_ID)).thenReturn(Optional.of(conversation));
            when(facts.findByContactId(CONTACT_ID)).thenReturn(List.of());
            when(facts.findCurrentByContactId(eq(CONTACT_ID), any())).thenReturn(List.of());
            when(pixCheckout.enabled()).thenReturn(true);
            when(termsAcceptance.requireAcceptedEvidence(any())).thenReturn(mock(TermsConsentAudit.class));
            tools = new StatefulDomainToolService(TestTermsDocuments.service(), conversations, facts,
                    transcript);
            tools.setPixCheckoutService(pixCheckout);
            tools.setFiscalDataService(fiscalData);
            tools.setFiscalFormService(fiscalForms);
            tools.setMinorConsentService(minorConsent);
            tools.setPrivateLinkDelivery(privateLinks);
            tools.setTermsAcceptanceUseCase(termsAcceptance);
        }

        private ToolExecutionContext context() {
            return new ToolExecutionContext(new ActiveTurnLease("session-1", "turn-1", CONTACT_ID,
                    "message-1", ActiveTurnLeaseStatus.RUNNING, NOW, NOW.plusSeconds(30), null, 0,
                    "claim-1", List.of("message-1")), NOW);
        }
    }

    @Test
    void asksForThePaymentMethodBeforeSendingAnOrderFiscalLink() {
        Fixture fixture = new Fixture();
        var orders = mock(OpenOrderService.class);
        fixture.tools.setOpenOrderService(orders);
        var item = mock(OpenOrderService.OrderView.Item.class);
        when(orders.get(CONTACT_ID)).thenReturn(new OpenOrderService.OrderView(List.of(item),
                new java.math.BigDecimal("400"), "Sala", true, null, 2L, List.of(), false, "order-1"));

        var rejection = assertThrows(DomainToolInvocationUseCase.DomainRejectionException.class,
                () -> fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA,
                        CONTACT_ID, Map.of(), fixture.context()));

        assertThat(rejection.nextAction()).isEqualTo("ASK_FOR_PAYMENT_METHOD");
        assertThat(rejection.missingFields()).containsExactly("paymentMethod");
        verifyNoInteractions(fixture.fiscalForms, fixture.privateLinks);
    }

    @Test
    void anOpenOrderRequiresItsOwnTermsAndFiscalForm() {
        Fixture fixture = new Fixture();
        var orders = mock(OpenOrderService.class);
        fixture.tools.setOpenOrderService(orders);
        var item = mock(OpenOrderService.OrderView.Item.class);
        when(orders.get(CONTACT_ID)).thenReturn(new OpenOrderService.OrderView(List.of(item),
                new java.math.BigDecimal("400"), "Sala", false, 1, 2L, List.of(), false, "order-1"));

        var terms = assertThrows(DomainToolInvocationUseCase.DomainRejectionException.class,
                () -> fixture.tools.execute(DomainToolName.PREPARE_TERMS, CONTACT_ID,
                        Map.of("serviceType", "DECOR_INTERIORES"), fixture.context()));
        assertThat(terms.code()).isEqualTo("ORDER_TERMS_REQUIRED");
        assertThat(terms.nextAction()).isEqualTo("PREPARE_ORDER_PAYMENT");

        var fiscal = assertThrows(DomainToolInvocationUseCase.DomainRejectionException.class,
                () -> fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA, CONTACT_ID,
                        Map.of("paymentMethod", "PIX"), fixture.context()));
        assertThat(fiscal.code()).isEqualTo("FISCAL_DATA_TOO_EARLY");
        assertThat(fiscal.nextAction()).isEqualTo("PREPARE_ORDER_PAYMENT");
        verifyNoInteractions(fixture.fiscalForms, fixture.privateLinks);
    }

    @Test
    void acceptedOrderBindsTheExplicitMethodToThePrivateLink() {
        Fixture fixture = new Fixture();
        var orders = mock(OpenOrderService.class);
        fixture.tools.setOpenOrderService(orders);
        var item = mock(OpenOrderService.OrderView.Item.class);
        when(orders.get(CONTACT_ID)).thenReturn(new OpenOrderService.OrderView(List.of(item),
                new java.math.BigDecimal("400"), "Sala", true, null, 2L, List.of(), false, "order-1"));
        when(fixture.fiscalForms.open(CONTACT_ID, "conversation-1", "order-1", 2L, PaymentMethod.PIX))
                .thenReturn(new FiscalFormService.Link("id", "token", "/link", "https://test/link",
                        NOW.plusSeconds(3600), "123456"));
        var result = fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA,
                CONTACT_ID, Map.of("paymentMethod", "PIX"), fixture.context());
        assertThat(result).containsEntry("status", "PENDING").doesNotContainKeys("pageUrl", "verificationCode");
        verify(fixture.fiscalForms).open(CONTACT_ID, "conversation-1", "order-1", 2L, PaymentMethod.PIX);
    }
}
