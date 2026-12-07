package br.com.urbana.connect.infrastructure.notice;

import br.com.urbana.connect.application.notice.MetaNoticeTransportProperties;
import br.com.urbana.connect.application.notice.NoticeProperties;
import br.com.urbana.connect.application.notice.NoticeTemplateCatalog;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryMode;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryOutcome;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The provider seam is a local HTTP server. No test reads real credentials,
 * calls graph.facebook.com or uses a real template.
 */
class MetaNoticeTransportTest {
    private static final String PHONE_NUMBER_ID = "123456789012345";
    private static final String TOKEN = "test-token-not-real-123";
    private static final String RECIPIENT = "5511999999999";
    private static final String BODY =
            "Pagamento aprovado. O briefing de Decor Interiores (Sala) está disponível: "
                    + "https://briefing.urbana.test/briefing/opaque-token";
    private static final String LOCATOR = "https://briefing.urbana.test/briefing/opaque-token";
    private static final String TEMPLATE_NAME = "fixture_payment_approved";

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeMeta fake;
    private NoticeProperties noticeProperties;

    @BeforeEach
    void setUp() throws IOException {
        fake = new FakeMeta();
        noticeProperties = new NoticeProperties();
        noticeProperties.setEnabled(true);
        noticeProperties.setDispatchEnabled(true);
    }

    @AfterEach
    void tearDown() {
        fake.stop();
    }

    @Test
    void freeTextUsesTheOfficialTextPayloadAndReportsProviderAcceptanceOnly() {
        fake.respond(200, """
                {"messaging_product":"whatsapp","contacts":[{"wa_id":"%s"}],
                 "messages":[{"id":"wamid.fixture-1"}]}
                """.formatted(RECIPIENT));

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.ACCEPTED);
        assertThat(receipt.providerMessageId()).isEqualTo("wamid.fixture-1");
        assertThat(fake.requests.get()).isOne();
        assertThat(fake.method).isEqualTo("POST");
        assertThat(fake.path).isEqualTo("/v25.0/" + PHONE_NUMBER_ID + "/messages");
        assertThat(fake.authorization).isEqualTo("Bearer " + TOKEN);
        assertThat(fake.contentType).startsWith("application/json");

        JsonNode payload = read(fake.body);
        assertThat(payload.path("messaging_product").asText()).isEqualTo("whatsapp");
        assertThat(payload.path("recipient_type").asText()).isEqualTo("individual");
        assertThat(payload.path("to").asText()).isEqualTo(RECIPIENT);
        assertThat(payload.path("type").asText()).isEqualTo("text");
        assertThat(payload.path("text").path("body").asText()).isEqualTo(BODY);
        assertThat(payload.has("template")).isFalse();
    }

    @Test
    void sendsFreeTextNoticeToTheCompleteBrazilianMobileNumber() {
        OutboundNotice notice = new OutboundNotice(NoticeKind.PAYMENT_APPROVED, "558391234567",
                NoticeDeliveryMode.FREE_TEXT, BODY, null, null, List.of());

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2)).send(notice);

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.ACCEPTED);
        assertThat(read(fake.body).path("to").asText()).isEqualTo("5583991234567");
    }

    @Test
    void anApprovedTemplateUsesOnlyTheConfiguredBodyWithOrderedParameters() {
        approvePaymentTemplate(noticeProperties);

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(templateNotice(TEMPLATE_NAME, "pt_BR"));

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.ACCEPTED);
        JsonNode payload = read(fake.body);
        assertThat(payload.path("type").asText()).isEqualTo("template");
        assertThat(payload.has("text")).isFalse();
        JsonNode template = payload.path("template");
        assertThat(template.path("name").asText()).isEqualTo(TEMPLATE_NAME);
        assertThat(template.path("language").path("code").asText()).isEqualTo("pt_BR");
        JsonNode component = template.path("components").path(0);
        assertThat(component.path("type").asText()).isEqualTo("body");
        assertThat(component.path("parameters")).hasSize(3);
        assertThat(component.path("parameters").path(0).path("type").asText()).isEqualTo("text");
        assertThat(component.path("parameters").path(0).path("text").asText())
                .isEqualTo("Decor Interiores");
        assertThat(component.path("parameters").path(1).path("text").asText()).isEqualTo("Sala");
        assertThat(component.path("parameters").path(2).path("text").asText()).isEqualTo(LOCATOR);
    }

    @Test
    void anUnbilledUnapprovedOrUnpricedTemplateIsRejectedBeforeAnyHttpCall() {
        noticeProperties.setBilledTemplateSendEnabled(false);
        approvePaymentTemplateValues(noticeProperties);
        assertRejectedWithoutHttp(templateNotice(TEMPLATE_NAME, "pt_BR"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);

        noticeProperties.setBilledTemplateSendEnabled(true);
        approvePaymentTemplateValues(noticeProperties);
        noticeProperties.getPaymentApproved().setApproved(false);
        assertRejectedWithoutHttp(templateNotice(TEMPLATE_NAME, "pt_BR"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);

        noticeProperties.getPaymentApproved().setApproved(true);
        noticeProperties.getPaymentApproved().setCostVerified(false);
        assertRejectedWithoutHttp(templateNotice(TEMPLATE_NAME, "pt_BR"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);

        noticeProperties.getPaymentApproved().setCostVerified(true);
        noticeProperties.getPaymentApproved().setVerifiedCost(BigDecimal.ZERO);
        assertRejectedWithoutHttp(templateNotice(TEMPLATE_NAME, "pt_BR"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);

        assertThat(fake.requests.get()).isZero();
    }

    @Test
    void aTemplateMustMatchTheLocallyAuthorizedNameAndLanguage() {
        approvePaymentTemplate(noticeProperties);

        assertRejectedWithoutHttp(templateNotice("another_fixture", "pt_BR"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);
        assertRejectedWithoutHttp(templateNotice(TEMPLATE_NAME, "en_US"),
                MetaNoticeTransport.TEMPLATE_NOT_AUTHORIZED);
        assertThat(fake.requests.get()).isZero();
    }

    @Test
    void missingOrInvalidConfigurationFailsClosedBeforeBuildingAProductionClient() {
        MetaNoticeTransportProperties properties = new MetaNoticeTransportProperties();
        NoticeTemplateCatalog catalog = new NoticeTemplateCatalog(noticeProperties);
        properties.setPhoneNumberId("");
        properties.setAccessToken(TOKEN);
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("phone-number-id");

        properties.setPhoneNumberId(PHONE_NUMBER_ID);
        properties.setAccessToken(" ");
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("access-token");

        properties.setAccessToken(TOKEN);
        properties.setApiVersion("v25.0/../../escape");
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("api-version");

        properties.setApiVersion("v25.0");
        properties.setPhoneNumberId("12ab");
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("phone-number-id");

        properties.setPhoneNumberId(PHONE_NUMBER_ID);
        properties.setRequestTimeout(Duration.ZERO);
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("request-timeout");

        properties.setRequestTimeout(Duration.ofSeconds(10));
        properties.setConnectTimeout(Duration.ZERO);
        assertThatThrownBy(() -> MetaNoticeTransport.forGraphApi(properties, catalog))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("connect-timeout");
        assertThat(properties.toString()).doesNotContain(TOKEN, PHONE_NUMBER_ID);
    }

    @Test
    void noticesAreDisabledByDefaultAndTheMetaTransportIsNotSelectedImplicitly() {
        assertThat(new NoticeProperties().getTransport())
                .isEqualTo(NoticeProperties.TransportMode.DISABLED);
        assertThat(new MetaNoticeTransportProperties().getPhoneNumberId()).isEmpty();
        assertThat(new MetaNoticeTransportProperties().getAccessToken()).isEmpty();
    }

    @Test
    void clientErrorsAreKnownRejectionsWithABoundedCode() {
        fake.respond(400, """
                {"error":{"message":"Invalid parameter recipient %s",
                 "code":131026,"fbtrace_id":"provider-trace-secret"}}
                """.formatted(RECIPIENT));

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.REJECTED);
        assertThat(receipt.failureCode()).isEqualTo(MetaNoticeTransport.META_REQUEST_REJECTED);
        assertThat(receipt.failureCode()).doesNotContain(RECIPIENT, "Invalid", "trace");
        assertThat(fake.requests.get()).isOne();
    }

    @Test
    void authAndRateLimitResponsesAreKnownRejections() {
        fake.respond(401, "{\"error\":{\"message\":\"bad token\"}}");
        NoticeDeliveryReceipt unauthorized = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());
        assertThat(unauthorized.outcome()).isEqualTo(NoticeDeliveryOutcome.REJECTED);
        assertThat(unauthorized.failureCode()).isEqualTo(MetaNoticeTransport.META_AUTH_REJECTED);

        fake.respond(429, "{\"error\":{\"message\":\"slow down\"}}");
        NoticeDeliveryReceipt throttled = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());
        assertThat(throttled.outcome()).isEqualTo(NoticeDeliveryOutcome.REJECTED);
        assertThat(throttled.failureCode()).isEqualTo(MetaNoticeTransport.META_RATE_LIMITED);
        assertThat(fake.requests.get()).isEqualTo(2);
    }

    @Test
    void serverErrorsAreUnknownAndTheTransportNeverRetriesByItself() {
        fake.respond(500, "{\"error\":{\"message\":\"provider secret detail\"}}");

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.UNKNOWN);
        assertThat(receipt.failureCode()).isEqualTo(MetaNoticeTransport.META_SERVER_ERROR);
        assertThat(fake.requests.get()).isOne();
    }

    @Test
    void anIoFailureIsUnknownAndTheTransportNeverRetriesByItself() {
        fake.stop();

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.UNKNOWN);
        assertThat(receipt.failureCode()).isEqualTo(MetaNoticeTransport.META_IO_ERROR);
    }

    @Test
    void aTimeoutAfterSubmissionIsUnknownAndIsNotRetried() {
        fake.delayMillis = 400;

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofMillis(100))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.UNKNOWN);
        assertThat(receipt.failureCode()).isEqualTo(MetaNoticeTransport.META_TIMEOUT);
        assertThat(fake.requests.get()).isOne();
    }

    @Test
    void aRedirectIsUnknownAndIsNeverFollowed() {
        fake.redirect("/somewhere-else");

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.UNKNOWN);
        assertThat(receipt.failureCode()).isEqualTo(MetaNoticeTransport.META_UNEXPECTED_REDIRECT);
        assertThat(fake.requests.get()).isOne();
    }

    @Test
    void requestTimeoutAndUnexpectedClientStatusRemainBounded() {
        fake.respond(408, "{}");
        NoticeDeliveryReceipt timedOut = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());
        assertThat(timedOut.outcome()).isEqualTo(NoticeDeliveryOutcome.UNKNOWN);
        assertThat(timedOut.failureCode()).isEqualTo(MetaNoticeTransport.META_TIMEOUT);

        fake.respond(409, "{\"error\":{\"message\":\"conflict detail\"}}");
        NoticeDeliveryReceipt conflict = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());
        assertThat(conflict.outcome()).isEqualTo(NoticeDeliveryOutcome.REJECTED);
        assertThat(conflict.failureCode()).isEqualTo("META_HTTP_409");
        assertThat(fake.requests.get()).isEqualTo(2);
    }

    @Test
    void anOversizedTemplateParameterIsRejectedBeforeAnyHttpCall() {
        approvePaymentTemplate(noticeProperties);
        OutboundNotice notice = new OutboundNotice(NoticeKind.PAYMENT_APPROVED, RECIPIENT,
                NoticeDeliveryMode.TEMPLATE, "", TEMPLATE_NAME, "pt_BR",
                List.of("x".repeat(1025)));

        assertRejectedWithoutHttp(notice, MetaNoticeTransport.INVALID_TEMPLATE_PARAMETERS);
        assertThat(fake.requests.get()).isZero();
    }

    @Test
    void providerAcceptanceWithoutAMessageIdIsNotTreatedAsFailureOrAsDelivery() {
        fake.respond(200, "{\"messaging_product\":\"whatsapp\"}");

        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());

        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.ACCEPTED);
        assertThat(receipt.providerMessageId()).isNull();
        assertThat(receipt.failureCode()).isNull();

        fake.respond(200, "not-json-at-all");
        NoticeDeliveryReceipt unreadable = transport("v25.0", Duration.ofSeconds(2))
                .send(freeTextNotice());
        assertThat(unreadable.outcome()).isEqualTo(NoticeDeliveryOutcome.ACCEPTED);
        assertThat(unreadable.providerMessageId()).isNull();
    }

    @Test
    void anInvalidRecipientOrOversizedBodyIsRejectedWithoutCallingTheProvider() {
        assertRejectedWithoutHttp(new OutboundNotice(NoticeKind.PAYMENT_APPROVED,
                        "55 11 99999-9999", NoticeDeliveryMode.FREE_TEXT, BODY, null, null, List.of()),
                MetaNoticeTransport.INVALID_RECIPIENT);

        String oversized = "x".repeat(4097);
        assertRejectedWithoutHttp(new OutboundNotice(NoticeKind.PAYMENT_APPROVED,
                        RECIPIENT, NoticeDeliveryMode.FREE_TEXT, oversized, null, null, List.of()),
                MetaNoticeTransport.INVALID_MESSAGE_BODY);
        assertThat(fake.requests.get()).isZero();
    }

    @Test
    void logsNeverContainTheTokenRecipientBodyLocatorParametersOrProviderPayload() {
        Logger logger = (Logger) LoggerFactory.getLogger(MetaNoticeTransport.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            approvePaymentTemplate(noticeProperties);
            MetaNoticeTransport subject = transport("v25.0", Duration.ofSeconds(2));

            fake.respond(200, "{\"messages\":[{\"id\":\"wamid.fixture-2\"}]}");
            subject.send(freeTextNotice());
            subject.send(templateNotice(TEMPLATE_NAME, "pt_BR"));

            fake.respond(400, """
                    {"error":{"message":"Invalid parameter recipient %s",
                     "fbtrace_id":"provider-trace-secret"}}
                    """.formatted(RECIPIENT));
            subject.send(freeTextNotice());

            fake.respond(500, "{\"error\":{\"message\":\"provider secret detail\"}}");
            subject.send(freeTextNotice());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertThat(appender.list).isNotEmpty();
        for (ILoggingEvent event : appender.list) {
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getFormattedMessage())
                    .doesNotContain(TOKEN, RECIPIENT, BODY, LOCATOR, TEMPLATE_NAME,
                            "Decor Interiores", "Sala", "Invalid parameter",
                            "provider-trace-secret", "provider secret detail");
        }
    }

    private MetaNoticeTransport transport(String apiVersion, Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        RestClient client = RestClient.builder()
                .baseUrl(fake.baseUrl())
                .requestFactory(factory)
                .build();
        return new MetaNoticeTransport(client, PHONE_NUMBER_ID, TOKEN, apiVersion,
                new NoticeTemplateCatalog(noticeProperties));
    }

    private void assertRejectedWithoutHttp(OutboundNotice notice, String expectedCode) {
        NoticeDeliveryReceipt receipt = transport("v25.0", Duration.ofSeconds(2)).send(notice);
        assertThat(receipt.outcome()).isEqualTo(NoticeDeliveryOutcome.REJECTED);
        assertThat(receipt.failureCode()).isEqualTo(expectedCode);
    }

    private OutboundNotice freeTextNotice() {
        return new OutboundNotice(NoticeKind.PAYMENT_APPROVED, RECIPIENT,
                NoticeDeliveryMode.FREE_TEXT, BODY, null, null, List.of());
    }

    private OutboundNotice templateNotice(String name, String language) {
        return new OutboundNotice(NoticeKind.PAYMENT_APPROVED, RECIPIENT,
                NoticeDeliveryMode.TEMPLATE, "", name, language,
                List.of("Decor Interiores", "Sala", LOCATOR));
    }

    private void approvePaymentTemplate(NoticeProperties properties) {
        properties.setBilledTemplateSendEnabled(true);
        approvePaymentTemplateValues(properties);
    }

    private void approvePaymentTemplateValues(NoticeProperties properties) {
        properties.getPaymentApproved().setName(TEMPLATE_NAME);
        properties.getPaymentApproved().setLanguage("pt_BR");
        properties.getPaymentApproved().setCategory("UTILITY");
        properties.getPaymentApproved().setApproved(true);
        properties.getPaymentApproved().setCostVerified(true);
        properties.getPaymentApproved().setVerifiedCost(new BigDecimal("0.008"));
        properties.getPaymentApproved().setCostCurrency("USD");
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (IOException invalid) {
            throw new AssertionError("invalid JSON captured from the fake provider", invalid);
        }
    }

    /** Minimal local stand-in for the Meta Graph messages endpoint. */
    private static final class FakeMeta {
        private final HttpServer server;
        private final String baseUrl;
        private final AtomicInteger requests = new AtomicInteger();
        private boolean stopped;
        private volatile int responseStatus = 200;
        private volatile String responseBody = "{\"messages\":[{\"id\":\"wamid.fixture\"}]}";
        private volatile String redirectLocation;
        private volatile long delayMillis;
        private volatile String method;
        private volatile String path;
        private volatile String authorization;
        private volatile String contentType;
        private volatile String body;

        private FakeMeta() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.start();
        }

        private void respond(int status, String payload) {
            this.responseStatus = status;
            this.responseBody = payload;
            this.redirectLocation = null;
        }

        private void redirect(String location) {
            this.responseStatus = 302;
            this.responseBody = "";
            this.redirectLocation = location;
        }

        private String baseUrl() {
            return baseUrl;
        }

        private void handle(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            method = exchange.getRequestMethod();
            path = exchange.getRequestURI().getPath();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            if (redirectLocation != null) {
                exchange.getResponseHeaders().add("Location", redirectLocation);
            }
            byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, payload.length == 0 ? -1 : payload.length);
            if (payload.length > 0) {
                exchange.getResponseBody().write(payload);
            }
            exchange.close();
        }

        private void stop() {
            if (!stopped) {
                stopped = true;
                server.stop(0);
            }
        }
    }
}
