package br.com.urbana.connect.application.briefing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BriefingFormPolicyTest {
    @Test
    void allFourOfficialServicesHaveAnEnabledForm() {
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_INTERIORES")).isPresent();
        assertThat(BriefingFormPolicy.requirementsFor("decor_interiores")).isPresent();
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_PINTURA")).isPresent();
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_FACHADA")).isPresent();
        assertThat(BriefingFormPolicy.requirementsFor("DECOR_REFORMA")).isPresent();
    }

    @Test
    void unknownServicesStayClosed() {
        assertThat(BriefingFormPolicy.requirementsFor(null)).isEmpty();
        assertThat(BriefingFormPolicy.requirementsFor("UNKNOWN")).isEmpty();
    }
}
