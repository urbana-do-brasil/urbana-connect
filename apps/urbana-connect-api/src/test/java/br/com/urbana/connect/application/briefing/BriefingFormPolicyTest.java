package br.com.urbana.connect.application.briefing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BriefingFormPolicyTest {
    @Test
    void onlyTheArchitectValidatedServiceHasAnEnabledForm() {
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_INTERIORES")).isPresent();
        assertThat(BriefingFormPolicy.requirementsFor("decor_interiores")).isPresent();
    }

    @Test
    void theThreeUnvalidatedServicesStayClosedInsteadOfInventingRequirements() {
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_PINTURA")).isEmpty();
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_FACHADA")).isEmpty();
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_REFORMA")).isEmpty();
        assertThat(BriefingFormPolicy.requirementsFor(null)).isEmpty();
        assertThat(BriefingFormPolicy.requirementsFor("UNKNOWN")).isEmpty();
    }
}
