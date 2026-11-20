package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.briefing.BriefingRetentionService;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Minimal independent wiring for the cross-slice safety changes. It does not
 * replace the notice transport or template configuration owned by #78.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
@ConditionalOnProperty(name = "urbana.notices.enabled", havingValue = "true")
public class NoticeSafetyConfiguration {

    @Bean
    public NoticeEligibilityGate noticeEligibilityGate(
            BriefingRetentionGateway retentions,
            BriefingDraftGateway drafts,
            ObjectProvider<ApprovedBriefingReader> approvedBriefings) {
        return new BriefingNoticeEligibilityGate(retentions, drafts,
                approvedBriefings.getIfAvailable());
    }

    @Bean
    public NoticeDisposalCoordinator noticeDisposalCoordinator(
            OperationalNoticeService notices,
            BriefingLocatorVault locators,
            BriefingRetentionService retentionService) {
        NoticeDisposalCoordinator coordinator = new NoticeDisposalCoordinator(notices, locators);
        retentionService.setDisposalListener(coordinator);
        return coordinator;
    }

    @Bean
    public NoticeSafetyWiring noticeSafetyWiring(
            OperationalNoticeService notices,
            NoticeEligibilityGate eligibilityGate,
            ObjectProvider<ReceptionTurnCoordinator> ownershipCoordinator) {
        notices.setEligibilityGate(eligibilityGate);
        ownershipCoordinator.ifAvailable(notices::setOwnershipCoordinator);
        return new NoticeSafetyWiring();
    }

    /** Marker bean that guarantees the setter wiring above runs at startup. */
    public static final class NoticeSafetyWiring {
    }
}
