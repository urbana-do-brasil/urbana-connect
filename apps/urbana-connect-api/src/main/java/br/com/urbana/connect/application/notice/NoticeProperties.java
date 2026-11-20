package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticeKind;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Default-off WhatsApp notice configuration. Template names, costs and
 * approvals are supplied locally by operations after they have been validated
 * with Meta; no value is inferred or created by this application.
 */
@ConfigurationProperties(prefix = "urbana.notices")
public class NoticeProperties {
    private static final Duration DEFAULT_WINDOW = Duration.ofHours(24);
    private static final Duration DEFAULT_CLAIM_LEASE = Duration.ofSeconds(30);
    private static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofMinutes(2);

    private boolean enabled;
    private boolean dispatchEnabled;
    private boolean billedTemplateSendEnabled;
    private TransportMode transport = TransportMode.DISABLED;
    private String locatorKey = "";
    private String ownershipTopology = "jvm-local";
    private Duration customerServiceWindow = DEFAULT_WINDOW;
    private Duration claimLease = DEFAULT_CLAIM_LEASE;
    private Duration sendTimeout = DEFAULT_SEND_TIMEOUT;
    private Template paymentApproved = new Template();
    private Template correctionRequested = new Template();
    private Template briefingApproved = new Template();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isDispatchEnabled() {
        return dispatchEnabled;
    }

    public void setDispatchEnabled(boolean dispatchEnabled) {
        this.dispatchEnabled = dispatchEnabled;
    }

    public boolean isBilledTemplateSendEnabled() {
        return billedTemplateSendEnabled;
    }

    public void setBilledTemplateSendEnabled(boolean billedTemplateSendEnabled) {
        this.billedTemplateSendEnabled = billedTemplateSendEnabled;
    }

    public TransportMode getTransport() {
        return transport;
    }

    public void setTransport(TransportMode transport) {
        this.transport = transport == null ? TransportMode.DISABLED : transport;
    }

    public String getLocatorKey() {
        return locatorKey;
    }

    public void setLocatorKey(String locatorKey) {
        this.locatorKey = locatorKey == null ? "" : locatorKey.trim();
    }

    public String getOwnershipTopology() {
        return ownershipTopology;
    }

    public void setOwnershipTopology(String ownershipTopology) {
        this.ownershipTopology = ownershipTopology == null ? "" : ownershipTopology.trim();
    }

    /**
     * The only supported topology is a single process that shares the
     * ReceptionTurnCoordinator with human takeover. A clustered claim is
     * refused rather than pretending a JVM-local lock is cross-process safe.
     */
    public boolean supportsJvmLocalOwnership() {
        return "jvm-local".equalsIgnoreCase(ownershipTopology);
    }

    public Duration getCustomerServiceWindow() {
        return customerServiceWindow;
    }

    public void setCustomerServiceWindow(Duration customerServiceWindow) {
        this.customerServiceWindow = customerServiceWindow;
    }

    public Duration effectiveCustomerServiceWindow() {
        if (customerServiceWindow == null || customerServiceWindow.isZero()
                || customerServiceWindow.isNegative()) {
            return DEFAULT_WINDOW;
        }
        return customerServiceWindow;
    }

    public Duration getClaimLease() {
        return claimLease;
    }

    public void setClaimLease(Duration claimLease) {
        this.claimLease = claimLease;
    }

    public Duration effectiveClaimLease() {
        if (claimLease == null || claimLease.isZero() || claimLease.isNegative()) {
            return DEFAULT_CLAIM_LEASE;
        }
        return claimLease;
    }

    public Duration getSendTimeout() {
        return sendTimeout;
    }

    public void setSendTimeout(Duration sendTimeout) {
        this.sendTimeout = sendTimeout;
    }

    public Duration effectiveSendTimeout() {
        if (sendTimeout == null || sendTimeout.isZero() || sendTimeout.isNegative()) {
            return DEFAULT_SEND_TIMEOUT;
        }
        return sendTimeout;
    }

    public Template getPaymentApproved() {
        return paymentApproved;
    }

    public void setPaymentApproved(Template paymentApproved) {
        this.paymentApproved = paymentApproved == null ? new Template() : paymentApproved;
    }

    public Template getCorrectionRequested() {
        return correctionRequested;
    }

    public void setCorrectionRequested(Template correctionRequested) {
        this.correctionRequested = correctionRequested == null ? new Template() : correctionRequested;
    }

    public Template getBriefingApproved() {
        return briefingApproved;
    }

    public void setBriefingApproved(Template briefingApproved) {
        this.briefingApproved = briefingApproved == null ? new Template() : briefingApproved;
    }

    public Template templateFor(NoticeKind kind) {
        return switch (kind) {
            case PAYMENT_APPROVED -> paymentApproved;
            case CORRECTION_REQUESTED -> correctionRequested;
            case BRIEFING_APPROVED -> briefingApproved;
        };
    }

    /** Disabled by default; an operator must explicitly select the Meta adapter. */
    public enum TransportMode {
        DISABLED,
        META
    }

    public static class Template {
        private String name = "";
        private String language = "pt_BR";
        private String category = "UTILITY";
        private boolean approved;
        private boolean costVerified;
        private BigDecimal verifiedCost = BigDecimal.ZERO;
        private String costCurrency = "USD";

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name == null ? "" : name.trim();
        }

        public String getLanguage() {
            return language;
        }

        public void setLanguage(String language) {
            this.language = language == null ? "" : language.trim();
        }

        public String getCategory() {
            return category;
        }

        public void setCategory(String category) {
            this.category = category == null ? "" : category.trim();
        }

        public boolean isApproved() {
            return approved;
        }

        public void setApproved(boolean approved) {
            this.approved = approved;
        }

        public boolean isCostVerified() {
            return costVerified;
        }

        public void setCostVerified(boolean costVerified) {
            this.costVerified = costVerified;
        }

        public BigDecimal getVerifiedCost() {
            return verifiedCost;
        }

        public void setVerifiedCost(BigDecimal verifiedCost) {
            this.verifiedCost = verifiedCost == null ? BigDecimal.ZERO : verifiedCost;
        }

        public String getCostCurrency() {
            return costCurrency;
        }

        public void setCostCurrency(String costCurrency) {
            this.costCurrency = costCurrency == null ? "" : costCurrency.trim();
        }
    }
}
