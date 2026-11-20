package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.infrastructure.notice.DisabledNoticeTransport;
import br.com.urbana.connect.infrastructure.notice.MetaNoticeTransport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Wiring stays default-off and fails closed before any provider call. */
class NoticeConfigurationTest {

    @Test
    void transportSelectionBindsCaseInsensitivelyAndRejectsUnknownValues() {
        assertThat(bindTransport("meta").getTransport())
                .isEqualTo(NoticeProperties.TransportMode.META);
        assertThat(bindTransport("disabled").getTransport())
                .isEqualTo(NoticeProperties.TransportMode.DISABLED);
        assertThatThrownBy(() -> bindTransport("sometimes"))
                .isInstanceOf(BindException.class);
    }

    @Test
    void absentExplicitSelectionKeepsTheRejectingTransport() {
        NoticeProperties properties = new NoticeProperties();
        NoticeTransport transport = new NoticeConfiguration().noticeTransport(properties,
                new MetaNoticeTransportProperties(),
                new NoticeTemplateCatalog(properties));

        assertThat(transport).isInstanceOf(DisabledNoticeTransport.class);
    }

    @Test
    void selectingMetaWithoutValidatedCredentialsFailsClosedAtStartup() {
        NoticeProperties properties = new NoticeProperties();
        properties.setTransport(NoticeProperties.TransportMode.META);
        NoticeTemplateCatalog templates = new NoticeTemplateCatalog(properties);

        assertThatThrownBy(() -> new NoticeConfiguration().noticeTransport(properties,
                new MetaNoticeTransportProperties(), templates))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("phone-number-id");
    }

    @Test
    void selectingMetaWithValidatedConfigurationBuildsTheProductionAdapter() {
        NoticeProperties properties = new NoticeProperties();
        properties.setTransport(NoticeProperties.TransportMode.META);
        MetaNoticeTransportProperties meta = new MetaNoticeTransportProperties();
        meta.setPhoneNumberId("123456789012345");
        meta.setAccessToken("test-token-not-real-123");

        NoticeTransport transport = new NoticeConfiguration().noticeTransport(properties, meta,
                new NoticeTemplateCatalog(properties));

        assertThat(transport).isInstanceOf(MetaNoticeTransport.class);
    }

    private NoticeProperties bindTransport(String value) {
        Binder binder = new Binder(new MapConfigurationPropertySource(
                Map.of("urbana.notices.transport", value)));
        return binder.bind("urbana.notices", Bindable.of(NoticeProperties.class))
                .orElseThrow(() -> new AssertionError("transport binding failed"));
    }
}
