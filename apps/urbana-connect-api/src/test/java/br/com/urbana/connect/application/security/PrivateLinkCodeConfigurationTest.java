package br.com.urbana.connect.application.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PrivateLinkCodeConfigurationTest {
    @Test
    void failsStartupWithBlankOrPreviouslyPublicSecretsInHomologation() {
        MockEnvironment homologation = new MockEnvironment();
        homologation.setActiveProfiles("hml", "poc");

        assertThatThrownBy(() -> PrivateLinkCode.configuredSecret("", homologation))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PrivateLinkCode.configuredSecret("local-mvp-only", homologation))
                .isInstanceOf(IllegalStateException.class);
        assertThat(PrivateLinkCode.configuredSecret("configured-example-secret", homologation))
                .isEqualTo("configured-example-secret");
    }

    @Test
    void localSimulatorCanShareAnEphemeralSecretForItsProcessLifetime() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("poc");

        String secret = PrivateLinkCode.configuredSecret("", local);
        assertThat(secret).isNotBlank().isNotEqualTo("local-mvp-only");
        assertThat(PrivateLinkCode.configuredSecret("", local)).isEqualTo(secret);
    }
}
