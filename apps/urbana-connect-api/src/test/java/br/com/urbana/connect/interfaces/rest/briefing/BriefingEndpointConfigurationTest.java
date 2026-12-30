package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingAccessService;
import br.com.urbana.connect.application.briefing.BriefingDraftService;
import br.com.urbana.connect.application.briefing.BriefingProperties;
import br.com.urbana.connect.interfaces.rest.payment.BriefingPageController;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BriefingEndpointConfigurationTest {
    private static final String ASAAS = "urbana.payments.asaas.enabled=true";
    private static final String HERMES_POC = "hermes.poc.enabled=true";
    private static final String HERMES_CHANNEL = "hermes.channel.enabled=true";
    private static final String FIXTURES = "urbana.briefing.poc-fixtures-enabled=true";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(BriefingPageController.class, BriefingCustomerController.class)
            .withBean(BriefingAccessService.class, () -> mock(BriefingAccessService.class))
            .withBean(BriefingDraftService.class, () -> mock(BriefingDraftService.class))
            .withBean(BriefingProperties.class, BriefingProperties::new);

    @ParameterizedTest(name = "{0}")
    @MethodSource("activationScenarios")
    void registersBothEndpointsOnlyForPaymentsOrExplicitFixtures(Scenario scenario) {
        runner.withPropertyValues(scenario.properties()).run(context -> {
            if (scenario.enabled()) {
                assertThat(context).hasSingleBean(BriefingPageController.class)
                        .hasSingleBean(BriefingCustomerController.class);
            } else {
                assertThat(context).doesNotHaveBean(BriefingPageController.class)
                        .doesNotHaveBean(BriefingCustomerController.class);
            }
        });
    }

    private static Stream<Scenario> activationScenarios() {
        return Stream.of(
                new Scenario("all flags unset", false),
                new Scenario("only Hermes POC", false, HERMES_POC),
                new Scenario("only Hermes channel", false, HERMES_CHANNEL),
                new Scenario("Hermes channel and fixtures without simulator", false, HERMES_CHANNEL, FIXTURES),
                new Scenario("only fixtures", false, FIXTURES),
                new Scenario("Hermes POC and fixtures with payments off", true, HERMES_POC, FIXTURES),
                new Scenario("only Asaas", true, ASAAS),
                new Scenario("Asaas and Hermes POC", true, ASAAS, HERMES_POC),
                new Scenario("Asaas and Hermes channel", true, ASAAS, HERMES_CHANNEL),
                new Scenario("Asaas and fixtures", true, ASAAS, FIXTURES),
                new Scenario("all flags on", true, ASAAS, HERMES_POC, HERMES_CHANNEL, FIXTURES));
    }

    private record Scenario(String name, boolean enabled, String... properties) {
        @Override
        public String toString() {
            return name;
        }
    }
}
