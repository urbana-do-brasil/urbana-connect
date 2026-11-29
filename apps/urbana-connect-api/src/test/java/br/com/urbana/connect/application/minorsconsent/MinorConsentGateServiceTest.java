package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.model.Cpf;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentDecision;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MinorConsentGateServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String UNIT = "unit-minor";
    private static final MinorConsentTerms TERMS = MinorConsentTerms.of("2026-11-29-mvp-draft",
            "Termo de teste com contato juridico@urbanadobrasil.com e (83) 98213-9699, "
                    + "guarda de três meses.");

    private MinorConsentAcceptanceGateway acceptances;
    private BriefingRetentionGateway retentions;
    private MinorConsentGateService gate;
    private MinorConsentRequest request;
    private MinorConsentAcceptance acceptance;

    @BeforeEach
    void setUp() {
        acceptances = mock(MinorConsentAcceptanceGateway.class);
        retentions = mock(BriefingRetentionGateway.class);
        gate = new MinorConsentGateService(acceptances, retentions, () -> TERMS);
        request = MinorConsentRequest.open("request-1", "token-hash", "conversation-1", "contact-1",
                UNIT, "DECOR_INTERIORES", "quarto", 7, TERMS, NOW, NOW.plusSeconds(86_400));
        acceptance = MinorConsentAcceptance.record(request, "acceptance-1", "Ana Responsável",
                Cpf.parse("52998224725"), "Rua A, 10", "(83) 98800-0000",
                "ana@example.com", "Bia", LocalDate.parse("2015-05-04"),
                LocalDate.parse("2026-11-29"), NOW);
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        when(acceptances.findByContractingUnitIdAndOrderRevision(UNIT, 7))
                .thenReturn(Optional.of(acceptance));
        when(acceptances.findLatestByContractingUnitId(UNIT)).thenReturn(Optional.of(acceptance));
    }

    @Test
    void returnsTheAcceptedEvidenceForTheExactUnitAndOrderRevision() {
        MinorConsentDecision decision = gate.requireAccepted(UNIT, 7);

        assertThat(decision.acceptanceId()).isEqualTo("acceptance-1");
        assertThat(decision.contractingUnitId()).isEqualTo(UNIT);
        assertThat(decision.orderRevision()).isEqualTo(7);
        assertThat(decision.termsVersion()).isEqualTo(TERMS.version());
        assertThat(decision.termsHash()).isEqualTo(TERMS.hash());
        assertThat(decision.maskedCpf()).isEqualTo("***.***.***-25");
    }

    @Test
    void failsClosedWhenNoAcceptanceExists() {
        when(acceptances.findByContractingUnitIdAndOrderRevision(UNIT, 7)).thenReturn(Optional.empty());
        when(acceptances.findLatestByContractingUnitId(UNIT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> gate.requireAccepted(UNIT, 7))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.REQUIRED);
    }

    @Test
    void rejectsAnAcceptanceFromAnotherOrderRevision() {
        when(acceptances.findByContractingUnitIdAndOrderRevision(UNIT, 8)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> gate.requireAccepted(UNIT, 8))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.STALE_REVISION);
    }

    @Test
    void blocksEveryChargeWhenTheUnitCarriesADisposalTombstone() {
        BriefingRetention retention = mock(BriefingRetention.class);
        when(retention.blocksContentAccess()).thenReturn(true);
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.of(retention));

        assertThatThrownBy(() -> gate.requireAccepted(UNIT, 7))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.PURGED);
    }

    @Test
    void rejectsAnAcceptanceForAnOutdatedTermVersion() {
        MinorConsentTerms updated = MinorConsentTerms.of("2027-01-01-mvp", "Termo revisado.");
        MinorConsentGateService updatedGate = new MinorConsentGateService(acceptances, retentions,
                () -> updated);

        assertThatThrownBy(() -> updatedGate.requireAccepted(UNIT, 7))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.TERMS_STALE);
    }

    @Test
    void rejectsBlankUnitsAndNegativeRevisions() {
        assertThatThrownBy(() -> gate.requireAccepted(" ", 7))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> gate.requireAccepted(UNIT, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
