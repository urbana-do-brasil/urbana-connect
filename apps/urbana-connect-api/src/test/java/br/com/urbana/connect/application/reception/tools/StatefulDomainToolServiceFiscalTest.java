package br.com.urbana.connect.application.reception.tools;

import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalDataResult;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StatefulDomainToolServiceFiscalTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String CONTACT_ID = "contact-1";

    @Test
    void opensThePrivateConsentLinkBeforeTheGeneralTerms() {
        Fixture fixture = new Fixture();
        MinorConsentRequest request = mock(MinorConsentRequest.class);
        when(fixture.minorConsent.open(eq(CONTACT_ID), eq("conversation-1"), anyLong()))
                .thenReturn(new MinorConsentService.OpenResult(request, "raw",
                        "/consentimento-menores/raw", "https://connect.test/consentimento-menores/raw"));

        Map<String, Object> result = fixture.tools.execute(DomainToolName.OPEN_MINOR_CONSENT,
                CONTACT_ID, Map.of(), fixture.context());

        assertThat(result).containsEntry("status", "PENDING")
                .containsEntry("pageUrl", "https://connect.test/consentimento-menores/raw");
        verify(fixture.minorConsent).open(eq(CONTACT_ID), eq("conversation-1"), anyLong());
    }

    @Test
    void collectsTheWholeFiscalBlockAsOneToolCall() {
        Fixture fixture = new Fixture();
        FiscalProfile profile = FiscalProfile.create("fiscal-1", "conversation-1", CONTACT_ID,
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                new FiscalAddress("01310000", "Av. Paulista", "150", "Sala 201", "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW);
        when(fixture.fiscalData.submit(eq(CONTACT_ID), any()))
                .thenReturn(new FiscalDataResult(profile, false));

        Map<String, Object> result = fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA,
                CONTACT_ID, fiscalArguments(), fixture.context());

        ArgumentCaptor<FiscalDataInput> input = ArgumentCaptor.forClass(FiscalDataInput.class);
        verify(fixture.fiscalData).submit(eq(CONTACT_ID), input.capture());
        assertThat(input.getValue().personType()).isEqualTo(FiscalPersonType.INDIVIDUAL);
        assertThat(input.getValue().taxId()).isEqualTo("52998224725");
        assertThat(input.getValue().country()).isEqualTo("Brasil");
        assertThat(result).containsEntry("status", "RECORDED")
                .containsEntry("taxIdMasked", "529.***.***-25")
                .containsEntry("nextAction", "PREPARE_PAYMENT");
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

    @Test
    void fiscalDataCannotBeCollectedBeforeTheTermsAcceptance() {
        Fixture fixture = new Fixture();
        when(fixture.fiscalData.submit(eq(CONTACT_ID), any()))
                .thenThrow(new FiscalDataTooEarlyException("terms first"));

        assertThatThrownBy(() -> fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA, CONTACT_ID,
                fiscalArguments(), fixture.context()))
                .isInstanceOfSatisfying(
                        DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("FISCAL_DATA_TOO_EARLY"));
    }

    @Test
    void changingTheFiscalIdentityOfAnOrderNeedsAHuman() {
        Fixture fixture = new Fixture();
        when(fixture.fiscalData.submit(eq(CONTACT_ID), any()))
                .thenThrow(new FiscalDataLockedException("locked"));

        assertThatThrownBy(() -> fixture.tools.execute(DomainToolName.COLLECT_FISCAL_DATA, CONTACT_ID,
                fiscalArguments(), fixture.context()))
                .isInstanceOfSatisfying(
                        DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> {
                            assertThat(rejection.code()).isEqualTo("FISCAL_DATA_LOCKED");
                            assertThat(rejection.nextAction()).isEqualTo("WAIT_OR_HANDOFF");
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
        private final MinorConsentService minorConsent = mock(MinorConsentService.class);
        private final TermsAcceptanceUseCase termsAcceptance = mock(TermsAcceptanceUseCase.class);
        private final StatefulDomainToolService tools;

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
            tools = new StatefulDomainToolService(new CommercialPolicyService(), conversations, facts,
                    transcript);
            tools.setPixCheckoutService(pixCheckout);
            tools.setFiscalDataService(fiscalData);
            tools.setMinorConsentService(minorConsent);
            tools.setTermsAcceptanceUseCase(termsAcceptance);
        }

        private ToolExecutionContext context() {
            return new ToolExecutionContext(new ActiveTurnLease("session-1", "turn-1", CONTACT_ID,
                    "message-1", ActiveTurnLeaseStatus.RUNNING, NOW, NOW.plusSeconds(30), null, 0,
                    "claim-1", List.of("message-1")), NOW);
        }
    }
}
