package br.com.urbana.connect.application.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpMethod;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
            @Value("${hermes.poc.enabled:false}") boolean pocEnabled,
            @Value("${urbana.payments.poc-api.enabled:false}") boolean paymentsPocEnabled,
            @Value("${operator.panel.enabled:false}") boolean operatorPanelEnabled,
            @Value("${operator.identity.enabled:false}") boolean operatorIdentityEnabled,
            @Value("${operator.legacy-reconciliation.enabled:false}") boolean operatorLegacyReconciliationEnabled,
            Environment environment) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(auth -> {
                auth.requestMatchers("/api/v1/health", "/api/v1/readiness", "/api/webhook", "/actuator/**").permitAll();
                // Provider and briefing endpoints perform their own token/gate
                // checks; the controllers are only present when the feature is enabled.
                auth.requestMatchers("/api/payments/asaas/webhook", "/briefing/**", "/briefing-assets/**")
                        .permitAll();
                // The fiscal data page is addressed by an unguessable locator and
                // the controller enforces its own token, expiry and one-time checks.
                auth.requestMatchers("/pagamento/dados-fiscais/**", "/fiscal-assets/**")
                        .permitAll();
                // The minors consent page is addressed by an unguessable locator
                // and the API performs its own page/token and tombstone checks.
                auth.requestMatchers("/consentimento-menores/**", "/consentimento-assets/**")
                        .permitAll();
                // Internal link issuance performs its own bearer-token check and
                // is default-deny when no token is configured.
                auth.requestMatchers("/internal/minors-consent/**").permitAll();
                // Architect identity is enforced by the briefing controller; the
                // operator panel token is deliberately not reused.
                auth.requestMatchers("/api/briefing/architect/**").permitAll();
                // The isolated retention operations controller enforces its own
                // bearer credential and is only present when explicitly enabled.
                auth.requestMatchers("/api/briefing/retention/**").permitAll();
                // The controller performs the bearer-token check; only its
                // intended HTTP method is reachable anonymously.
                auth.requestMatchers(HttpMethod.POST, "/internal/poc/domain-tools/**").permitAll();
                auth.requestMatchers("/internal/finance/fiscal-reviews/**").permitAll();
                if (pocEnabled) {
                    auth.requestMatchers("/api/poc/conversations/**").permitAll();
                    if (environment.acceptsProfiles(Profiles.of("poc & !hml & !prod"))) {
                        auth.requestMatchers(HttpMethod.GET, "/termos/*.pdf").permitAll();
                    }
                }
                if (paymentsPocEnabled) {
                    auth.requestMatchers("/api/poc/payments/**").permitAll();
                }
                if (operatorIdentityEnabled) {
                    // These endpoints enforce their own origin and session checks.
                    auth.requestMatchers(HttpMethod.POST, "/api/operator/session", "/api/operator/session/activity",
                                    "/api/operator/session/first-access", "/api/operator/session/password")
                            .permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/api/operator/session").permitAll();
                    auth.requestMatchers(HttpMethod.DELETE, "/api/operator/session").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/api/operator/conversations",
                            "/api/operator/conversations/*").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/operator/conversations/*/assume",
                            "/api/operator/conversations/*/ownership/urba").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/operator/conversations/*/release").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/operator/conversations/*/messages",
                            "/api/operator/conversations/*/messages/reconcile").permitAll();
                    if (operatorLegacyReconciliationEnabled) {
                        auth.requestMatchers(HttpMethod.POST,
                                "/api/operator/admin/legacy-attendance/reconcile").permitAll();
                    }
                    auth.requestMatchers("/api/operator/accounts", "/api/operator/accounts/**").permitAll();
                }
                if (pocEnabled && operatorPanelEnabled && !operatorIdentityEnabled) {
                    // The legacy controller enforces its own required bearer
                    // token; no history or outbound operator route is anonymous.
                    // When individual identity is enabled the legacy surface is
                    // disabled so shared tokens cannot read operator data.
                    auth.requestMatchers("/api/operator/**").permitAll();
                }
                auth.anyRequest().authenticated();
            });
        return http.build();
    }
}
