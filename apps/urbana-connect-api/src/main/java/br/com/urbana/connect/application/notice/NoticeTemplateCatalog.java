package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticeKind;

import java.util.Locale;
import java.util.Optional;

/**
 * Reads only the locally supplied template metadata. Sending a billed template
 * requires all gates at once: the global billed-send switch, a non-blank
 * approved name/language/category, a verified positive cost and a recorded
 * customer authorization (checked separately by the dispatcher).
 */
public final class NoticeTemplateCatalog {
    private final NoticeProperties properties;

    public NoticeTemplateCatalog(NoticeProperties properties) {
        this.properties = properties;
    }

    public Optional<ApprovedTemplate> approved(NoticeKind kind) {
        if (!properties.isBilledTemplateSendEnabled()) {
            return Optional.empty();
        }
        NoticeProperties.Template template = properties.templateFor(kind);
        if (template == null || !template.isApproved() || !template.isCostVerified()) {
            return Optional.empty();
        }
        if (template.getName() == null || template.getName().isBlank()
                || template.getLanguage() == null || template.getLanguage().isBlank()
                || template.getCategory() == null || template.getCategory().isBlank()) {
            return Optional.empty();
        }
        if (template.getVerifiedCost() == null || template.getVerifiedCost().signum() <= 0
                || template.getCostCurrency() == null || template.getCostCurrency().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new ApprovedTemplate(template.getName(), template.getLanguage(),
                template.getCategory().toUpperCase(Locale.ROOT), template.getVerifiedCost(),
                template.getCostCurrency().toUpperCase(Locale.ROOT)));
    }

    public record ApprovedTemplate(String name, String language, String category,
                                   java.math.BigDecimal verifiedCost, String costCurrency) {
    }
}
