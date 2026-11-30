package br.com.urbana.connect.application.briefing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The destructive scheduler is a separate, default-off switch. Enabling the
 * manual operations console never turns automatic deletion on.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@ConditionalOnProperty(name = "urbana.briefing.retention.scheduler-enabled", havingValue = "true")
@EnableScheduling
public class RetentionSchedulingConfiguration {

    @Bean
    public RetentionDisposalScheduler retentionDisposalScheduler(
            BriefingRetentionService retentionService) {
        return new RetentionDisposalScheduler(retentionService);
    }
}
