package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.port.out.AiFundsAlertStore;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import br.com.urbana.connect.infrastructure.ai.openrouter.OpenRouterCreditsGateway;
import br.com.urbana.connect.infrastructure.mail.SmtpAiFundsAlertEmailGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.funds.MongoAiFundsAlertStore;
import br.com.urbana.connect.infrastructure.persistence.mongodb.funds.MongoAiFundsStateGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.funds.SpringDataAiFundsAlertRepository;
import br.com.urbana.connect.infrastructure.persistence.mongodb.funds.SpringDataAiFundsStateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/**
 * Default-off balance monitoring. The only provider operation is the official
 * read-only credits query; there is intentionally no purchase or recharge bean.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@EnableScheduling
@EnableConfigurationProperties(AiFundsProperties.class)
@ConditionalOnProperty(name = "urbana.ai-funds.enabled", havingValue = "true")
public class AiFundsConfiguration {

    @Bean
    public AiFundsStateGateway aiFundsStateGateway(SpringDataAiFundsStateRepository repository) {
        return new MongoAiFundsStateGateway(repository);
    }

    @Bean
    public AiFundsAlertStore aiFundsAlertStore(SpringDataAiFundsAlertRepository repository) {
        return new MongoAiFundsAlertStore(repository);
    }

    @Bean
    public AiFundsBalanceGateway aiFundsBalanceGateway(AiFundsProperties properties,
                                                       RestClient.Builder restClientBuilder,
                                                       Clock clock) {
        if (!"http".equalsIgnoreCase(properties.getTransport())) {
            throw new IllegalStateException("unsupported urbana.ai-funds.transport: "
                    + properties.getTransport());
        }
        RestClient.Builder builder = restClientBuilder.clone()
                .requestFactory(requestFactory(properties.getTimeout()));
        return new OpenRouterCreditsGateway(builder, properties.getBaseUrl(),
                properties.getManagementApiKey(), clock);
    }

    @Bean
    public AiFundsAlertEmailGateway aiFundsAlertEmailGateway(
            JavaMailSender mailSender,
            @Value("${spring.mail.username:}") String sender) {
        return new SmtpAiFundsAlertEmailGateway(mailSender, sender);
    }

    @Bean
    public AiFundsAlertNotifier aiFundsAlertNotifier(AiFundsAlertStore store,
                                                     AiFundsAlertEmailGateway email,
                                                     AiFundsProperties properties) {
        return new NotifyingAiFundsAlertGateway(store, email, properties.getAlertRecipients());
    }

    @Bean
    public AiFundsGate aiFundsGate(AiFundsStateGateway states) {
        return new AiFundsGate(states);
    }

    @Bean
    public AiFundsMonitorService aiFundsMonitorService(AiFundsBalanceGateway provider,
                                                       AiFundsStateGateway states,
                                                       AiFundsAlertNotifier alerts,
                                                       Clock clock,
                                                       AiFundsProperties properties) {
        return new AiFundsMonitorService(provider, states, alerts, clock,
                properties.getLowBalanceUsd());
    }

    @Bean
    @ConditionalOnProperty(name = "urbana.ai-funds.scheduler-enabled",
            havingValue = "true", matchIfMissing = true)
    public AiFundsMonitoringScheduler aiFundsMonitoringScheduler(AiFundsMonitorService monitor) {
        return new AiFundsMonitoringScheduler(monitor);
    }

    private static SimpleClientHttpRequestFactory requestFactory(Duration timeout) {
        Duration configured = timeout == null || timeout.isZero() || timeout.isNegative()
                ? Duration.ofSeconds(10) : timeout;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(configured);
        factory.setReadTimeout(configured);
        return factory;
    }
}
