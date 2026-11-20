package br.com.urbana.connect.application.scheduling;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * T08 is default-off. Enabling the slice requires an explicit authoritative
 * Google Agenda booking link; no agenda is inferred from another environment.
 * Dispatch is a separate opt-in because real WhatsApp delivery belongs to #78.
 */
@ConfigurationProperties(prefix = "urbana.scheduling")
public class SchedulingProperties {
    private static final Set<String> AUTHORITATIVE_HOSTS = Set.of(
            "calendar.google.com", "calendar.app.google");
    private static final Duration DEFAULT_CUSTOMER_SERVICE_WINDOW = Duration.ofHours(24);

    private boolean enabled;
    private String bookingUrl = "";
    private boolean dispatchEnabled;
    private boolean schedulerEnabled = true;
    private Duration customerServiceWindow = DEFAULT_CUSTOMER_SERVICE_WINDOW;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBookingUrl() {
        return bookingUrl;
    }

    public void setBookingUrl(String bookingUrl) {
        this.bookingUrl = bookingUrl == null ? "" : bookingUrl;
    }

    public boolean isDispatchEnabled() {
        return dispatchEnabled;
    }

    public void setDispatchEnabled(boolean dispatchEnabled) {
        this.dispatchEnabled = dispatchEnabled;
    }

    public boolean isSchedulerEnabled() {
        return schedulerEnabled;
    }

    public void setSchedulerEnabled(boolean schedulerEnabled) {
        this.schedulerEnabled = schedulerEnabled;
    }

    public Duration getCustomerServiceWindow() {
        return customerServiceWindow;
    }

    public void setCustomerServiceWindow(Duration customerServiceWindow) {
        this.customerServiceWindow = customerServiceWindow == null
                ? DEFAULT_CUSTOMER_SERVICE_WINDOW : customerServiceWindow;
    }

    public Duration effectiveCustomerServiceWindow() {
        if (customerServiceWindow == null || customerServiceWindow.isZero()
                || customerServiceWindow.isNegative()) {
            return DEFAULT_CUSTOMER_SERVICE_WINDOW;
        }
        return customerServiceWindow;
    }

    /**
     * Validates the link when the feature is enabled. Only an absolute HTTPS
     * link on a Google Calendar host is accepted, and the path must identify a
     * concrete booking page.
     */
    public URI validatedBookingUri() {
        String value = bookingUrl == null ? "" : bookingUrl.trim();
        if (value.isBlank()) {
            throw new IllegalStateException(
                    "urbana.scheduling.booking-url is required when scheduling is enabled");
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException failure) {
            throw new IllegalStateException("urbana.scheduling.booking-url is not a valid URI", failure);
        }
        if (!uri.isAbsolute() || !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalStateException(
                    "urbana.scheduling.booking-url must be an absolute https link");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalStateException(
                    "urbana.scheduling.booking-url must not contain user information");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!AUTHORITATIVE_HOSTS.contains(host)) {
            throw new IllegalStateException(
                    "urbana.scheduling.booking-url must use an authoritative Google Agenda host");
        }
        String path = uri.getPath();
        if (path == null || path.isBlank() || "/".equals(path)) {
            throw new IllegalStateException(
                    "urbana.scheduling.booking-url must identify a booking page path");
        }
        return uri;
    }
}
