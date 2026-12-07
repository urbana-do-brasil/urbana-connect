package br.com.urbana.connect.infrastructure.notice;

import br.com.urbana.connect.application.notice.MetaNoticeTransportProperties;
import br.com.urbana.connect.application.notice.NoticeTemplateCatalog;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryMode;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.infrastructure.whatsapp.MetaRecipient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Opt-in production adapter for the official WhatsApp Cloud API
 * ({@code POST https://graph.facebook.com/{version}/{phone-number-id}/messages}).
 *
 * <p>The durable T09 dispatcher owns the customer-service window, consent,
 * human ownership, funds and the paid-template gates; this adapter never
 * upgrades a free-text send to a template, never downgrades a template send to
 * free text and re-checks the locally authorized template before any network
 * call. It is assembled only after the outbox already won its claim.</p>
 *
 * <p>HTTP 2xx means Meta accepted the request for processing. It never means
 * delivered or read; delivery is only known from status webhooks outside this
 * scope. Deterministic 4xx responses are known rejections. Timeouts, I/O
 * failures, redirects and 5xx responses are uncertain outcomes and are never
 * retried here.</p>
 *
 * <p>No log line contains the access token, recipient, message body, locator,
 * template parameters or provider error payload. The provider message id is
 * returned in the receipt for the outbox, never logged.</p>
 */
public final class MetaNoticeTransport implements NoticeTransport {
    private static final Logger LOGGER = LoggerFactory.getLogger(MetaNoticeTransport.class);
    private static final String GRAPH_BASE_URL = "https://graph.facebook.com";
    private static final Pattern API_VERSION = Pattern.compile("v[0-9]{1,3}\\.[0-9]{1,2}");
    private static final Pattern PHONE_NUMBER_ID = Pattern.compile("[0-9]{5,32}");
    private static final Pattern RECIPIENT = Pattern.compile("[0-9]{8,15}");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_TEXT_LENGTH = 4096;
    private static final int MAX_TEMPLATE_PARAMETER_LENGTH = 1024;

    public static final String TEMPLATE_NOT_AUTHORIZED = "TEMPLATE_NOT_AUTHORIZED";
    public static final String INVALID_RECIPIENT = "INVALID_RECIPIENT";
    public static final String INVALID_MESSAGE_BODY = "INVALID_MESSAGE_BODY";
    public static final String INVALID_TEMPLATE_PARAMETERS = "INVALID_TEMPLATE_PARAMETERS";
    public static final String META_REQUEST_REJECTED = "META_REQUEST_REJECTED";
    public static final String META_AUTH_REJECTED = "META_AUTH_REJECTED";
    public static final String META_RATE_LIMITED = "META_RATE_LIMITED";
    public static final String META_SERVER_ERROR = "META_SERVER_ERROR";
    public static final String META_TIMEOUT = "META_TIMEOUT";
    public static final String META_IO_ERROR = "META_IO_ERROR";
    public static final String META_UNEXPECTED_REDIRECT = "META_UNEXPECTED_REDIRECT";

    private final RestClient client;
    private final String messagesPath;
    private final String accessToken;
    private final NoticeTemplateCatalog templates;

    /**
     * Production assembly. The Graph host is fixed here on purpose; there is no
     * configuration key that can redirect the adapter to another host.
     */
    public static MetaNoticeTransport forGraphApi(MetaNoticeTransportProperties properties,
                                                  NoticeTemplateCatalog templates) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(templates, "templates");
        String apiVersion = requireApiVersion(properties.getApiVersion());
        String phoneNumberId = requirePhoneNumberId(properties.getPhoneNumberId());
        String accessToken = requireAccessToken(properties.getAccessToken());
        Duration connectTimeout = requirePositive(properties.getConnectTimeout(),
                "urbana.notices.meta.connect-timeout");
        Duration requestTimeout = requirePositive(properties.getRequestTimeout(),
                "urbana.notices.meta.request-timeout");

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(requestTimeout);
        RestClient client = RestClient.builder()
                .baseUrl(GRAPH_BASE_URL)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
        return new MetaNoticeTransport(client, phoneNumberId, accessToken, apiVersion, templates);
    }

    /** Test seam: the test owns a local HTTP server and never reaches Meta. */
    MetaNoticeTransport(RestClient client, String phoneNumberId, String accessToken,
                        String apiVersion, NoticeTemplateCatalog templates) {
        this.client = Objects.requireNonNull(client, "client");
        this.accessToken = Objects.requireNonNull(accessToken, "accessToken");
        this.templates = Objects.requireNonNull(templates, "templates");
        this.messagesPath = "/" + Objects.requireNonNull(apiVersion, "apiVersion")
                + "/" + Objects.requireNonNull(phoneNumberId, "phoneNumberId") + "/messages";
    }

    @Override
    public NoticeDeliveryReceipt send(OutboundNotice notice) {
        Objects.requireNonNull(notice, "notice");
        if (!RECIPIENT.matcher(notice.phoneNumber()).matches()) {
            return NoticeDeliveryReceipt.rejected(INVALID_RECIPIENT);
        }
        Map<String, Object> payload;
        if (notice.deliveryMode() == NoticeDeliveryMode.FREE_TEXT) {
            if (notice.body().isBlank() || notice.body().length() > MAX_TEXT_LENGTH) {
                return NoticeDeliveryReceipt.rejected(INVALID_MESSAGE_BODY);
            }
            payload = textPayload(notice);
        } else {
            Optional<NoticeTemplateCatalog.ApprovedTemplate> authorized =
                    templates.approved(notice.kind());
            if (authorized.isEmpty() || !matches(authorized.orElseThrow(), notice)) {
                return NoticeDeliveryReceipt.rejected(TEMPLATE_NOT_AUTHORIZED);
            }
            if (!validParameters(notice.templateParameters())) {
                return NoticeDeliveryReceipt.rejected(INVALID_TEMPLATE_PARAMETERS);
            }
            payload = templatePayload(notice);
        }
        return post(notice, payload);
    }

    private NoticeDeliveryReceipt post(OutboundNotice notice, Map<String, Object> payload) {
        try {
            ResponseEntity<String> response = client.post()
                    .uri(messagesPath)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toEntity(String.class);
            int status = response.getStatusCode().value();
            if (response.getStatusCode().is2xxSuccessful()) {
                String providerMessageId = providerMessageId(response.getBody());
                LOGGER.info("notice_transport_accepted kind={} mode={}",
                        notice.kind(), notice.deliveryMode());
                return NoticeDeliveryReceipt.accepted(providerMessageId);
            }
            if (response.getStatusCode().is3xxRedirection()) {
                logUnknown(notice, META_UNEXPECTED_REDIRECT);
                return NoticeDeliveryReceipt.unknown(META_UNEXPECTED_REDIRECT);
            }
            return failedStatus(notice, status);
        } catch (RestClientResponseException rejected) {
            return failedStatus(notice, rejected.getStatusCode().value());
        } catch (RestClientException uncertain) {
            String code = causedByTimeout(uncertain) ? META_TIMEOUT : META_IO_ERROR;
            logUnknown(notice, code);
            return NoticeDeliveryReceipt.unknown(code);
        }
    }

    private NoticeDeliveryReceipt failedStatus(OutboundNotice notice, int status) {
        if (status >= 500 || status == 408) {
            String code = status == 408 ? META_TIMEOUT : META_SERVER_ERROR;
            logUnknown(notice, code);
            return NoticeDeliveryReceipt.unknown(code);
        }
        if (status >= 400) {
            return knownRejection(notice, status);
        }
        logUnknown(notice, META_UNEXPECTED_REDIRECT);
        return NoticeDeliveryReceipt.unknown(META_UNEXPECTED_REDIRECT);
    }

    private NoticeDeliveryReceipt knownRejection(OutboundNotice notice, int status) {
        String code = rejectionCode(status);
        LOGGER.warn("notice_transport_rejected kind={} mode={} status={} code={}",
                notice.kind(), notice.deliveryMode(), status, code);
        return NoticeDeliveryReceipt.rejected(code);
    }

    private static void logUnknown(OutboundNotice notice, String code) {
        LOGGER.warn("notice_transport_unknown kind={} mode={} code={}",
                notice.kind(), notice.deliveryMode(), code);
    }

    private static String rejectionCode(int status) {
        if (status == 401 || status == 403) {
            return META_AUTH_REJECTED;
        }
        if (status == 429) {
            return META_RATE_LIMITED;
        }
        if (status == 400 || status == 404 || status == 422) {
            return META_REQUEST_REJECTED;
        }
        return "META_HTTP_" + status;
    }

    private static boolean matches(NoticeTemplateCatalog.ApprovedTemplate authorized,
                                   OutboundNotice notice) {
        return authorized.name().equals(notice.templateName())
                && authorized.language().equals(notice.templateLanguage());
    }

    private static boolean validParameters(List<String> parameters) {
        if (parameters == null) {
            return true;
        }
        return parameters.stream().allMatch(value -> value != null
                && value.length() <= MAX_TEMPLATE_PARAMETER_LENGTH);
    }

    private static Map<String, Object> textPayload(OutboundNotice notice) {
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("preview_url", false);
        text.put("body", notice.body());

        Map<String, Object> payload = basePayload(notice);
        payload.put("type", "text");
        payload.put("text", text);
        return payload;
    }

    private static Map<String, Object> templatePayload(OutboundNotice notice) {
        Map<String, Object> language = new LinkedHashMap<>();
        language.put("code", notice.templateLanguage());

        Map<String, Object> template = new LinkedHashMap<>();
        template.put("name", notice.templateName());
        template.put("language", language);
        if (notice.templateParameters() != null && !notice.templateParameters().isEmpty()) {
            List<Map<String, Object>> parameters = notice.templateParameters().stream()
                    .map(value -> {
                        Map<String, Object> parameter = new LinkedHashMap<>();
                        parameter.put("type", "text");
                        parameter.put("text", value);
                        return parameter;
                    })
                    .toList();
            template.put("components", List.of(Map.of("type", "body",
                    "parameters", parameters)));
        }

        Map<String, Object> payload = basePayload(notice);
        payload.put("type", "template");
        payload.put("template", template);
        return payload;
    }

    private static Map<String, Object> basePayload(OutboundNotice notice) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messaging_product", "whatsapp");
        payload.put("recipient_type", "individual");
        payload.put("to", MetaRecipient.forPhoneNumber(notice.phoneNumber()));
        return payload;
    }

    private static String providerMessageId(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode id = JSON.readTree(body).path("messages").path(0).path("id");
            return id.isTextual() && !id.asText().isBlank() ? id.asText() : null;
        } catch (Exception unreadable) {
            // HTTP 2xx already proves acceptance; an unreadable body only means
            // the provider id is unavailable. Never turn that into a resend.
            return null;
        }
    }

    private static boolean causedByTimeout(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof HttpTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String requireApiVersion(String value) {
        if (value == null || !API_VERSION.matcher(value).matches()) {
            throw new IllegalStateException(
                    "urbana.notices.meta.api-version must be an official Graph version such as v25.0");
        }
        return value;
    }

    private static String requirePhoneNumberId(String value) {
        if (value == null || !PHONE_NUMBER_ID.matcher(value).matches()) {
            throw new IllegalStateException(
                    "urbana.notices.meta.phone-number-id must be numeric when the Meta transport is enabled");
        }
        return value;
    }

    private static String requireAccessToken(String value) {
        if (value == null || value.isBlank() || value.length() > 4096
                || !value.equals(value.trim())
                || value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalStateException(
                    "urbana.notices.meta.access-token must be a single non-blank token "
                            + "when the Meta transport is enabled");
        }
        return value;
    }

    private static Duration requirePositive(Duration value, String field) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(field + " must be positive");
        }
        return value;
    }
}
