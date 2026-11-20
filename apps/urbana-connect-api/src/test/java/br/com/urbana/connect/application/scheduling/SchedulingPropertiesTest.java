package br.com.urbana.connect.application.scheduling;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchedulingPropertiesTest {

    @Test
    void acceptsAnAuthoritativeHttpsGoogleAgendaLink() {
        SchedulingProperties properties = enabled("https://calendar.app.google/fixture-unit-booking");

        assertThat(properties.validatedBookingUri())
                .hasToString("https://calendar.app.google/fixture-unit-booking");
    }

    @Test
    void acceptsTheLongCalendarAppointmentsForm() {
        SchedulingProperties properties = enabled(
                "https://calendar.google.com/calendar/appointments/schedules/fixture-schedule");

        assertThat(properties.validatedBookingUri().getHost()).isEqualTo("calendar.google.com");
    }

    @Test
    void disabledFeatureDoesNotRequireALink() {
        SchedulingProperties properties = new SchedulingProperties();

        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.isDispatchEnabled()).isFalse();
        assertThat(properties.effectiveCustomerServiceWindow()).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void rejectsABlankLinkWhenEnabled() {
        SchedulingProperties properties = enabled(" ");

        assertThatThrownBy(properties::validatedBookingUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("booking-url is required");
    }

    @Test
    void rejectsHttpLinks() {
        SchedulingProperties properties = enabled("http://calendar.app.google/fixture");

        assertThatThrownBy(properties::validatedBookingUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("absolute https");
    }

    @Test
    void rejectsNonGoogleHosts() {
        SchedulingProperties properties = enabled("https://example.test/fixture");

        assertThatThrownBy(properties::validatedBookingUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("authoritative Google Agenda host");
    }

    @Test
    void rejectsALinkWithoutABookingPath() {
        SchedulingProperties properties = enabled("https://calendar.app.google/");

        assertThatThrownBy(properties::validatedBookingUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("booking page path");
    }

    @Test
    void rejectsEmbeddedUserInformation() {
        SchedulingProperties properties = enabled("https://someone@calendar.app.google/fixture");

        assertThatThrownBy(properties::validatedBookingUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("user information");
    }

    private static SchedulingProperties enabled(String bookingUrl) {
        SchedulingProperties properties = new SchedulingProperties();
        properties.setEnabled(true);
        properties.setBookingUrl(bookingUrl);
        return properties;
    }
}
