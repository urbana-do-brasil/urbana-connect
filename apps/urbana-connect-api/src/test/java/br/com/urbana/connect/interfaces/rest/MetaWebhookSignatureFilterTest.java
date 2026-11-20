package br.com.urbana.connect.interfaces.rest;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Synthetic HMAC tests; no provider, credential, or external call is used. */
class MetaWebhookSignatureFilterTest {
    private static final String APP_SECRET = "synthetic-meta-app-secret-for-tests";
    private static final String VERIFY_TOKEN = "different-subscribe-verify-token";
    private static final String BODY = """
            {
              "object": "whatsapp_business_account",
              "entry": []
            }
            """;

    @Test
    void disabledPrivateAuthPassesUnsignedLegacyPayload() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(false, "");
        MockHttpServletRequest request = post(BODY);
        AtomicBoolean called = new AtomicBoolean();

        filter.doFilter(request, new MockHttpServletResponse(), chain(called, new AtomicReference<>()));

        assertThat(called).isTrue();
    }

    @Test
    void missingSignatureIsRejectedBeforeTheChain() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(post(BODY), response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void tamperedBodyIsRejectedEvenWithAValidSignatureForTheOriginalBytes() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = post(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, signature(APP_SECRET, BODY));
        request.setContent(BODY.replace("}", " }").getBytes(StandardCharsets.UTF_8));
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void subscribeVerifyTokenIsNotAnAppSecretSignature() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = post(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, signature(VERIFY_TOKEN, BODY));
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void missingSeparateAppSecretRejectsEverythingSignedRequired() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, " ");
        MockHttpServletRequest request = post(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, signature(APP_SECRET, BODY));
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void malformedSignatureIsRejected() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = post(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, "sha256=not-hex");
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void validSignatureReplaysTheExactValidatedBytes() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = post(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, signature(APP_SECRET, BODY));
        AtomicBoolean called = new AtomicBoolean();
        AtomicReference<byte[]> replayed = new AtomicReference<>();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, replayed));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(called).isTrue();
        assertThat(replayed.get()).isEqualTo(BODY.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void getChallengeIsNotSubjectToThePostSignatureFilter() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/webhook");
        AtomicBoolean called = new AtomicBoolean();

        filter.doFilter(request, new MockHttpServletResponse(), chain(called, new AtomicReference<>()));

        assertThat(called).isTrue();
    }

    @Test
    void postWithTrailingSlashCannotBypassTheSignatureFilter() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhook/");
        request.setContentType("application/json");
        request.setContent(BODY.getBytes(StandardCharsets.UTF_8));
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    @Test
    void postPathParameterCannotBypassTheSignatureFilter() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, APP_SECRET);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhook;jsessionid=abc");
        request.setContentType("application/json");
        request.setContent(BODY.getBytes(StandardCharsets.UTF_8));
        AtomicBoolean called = new AtomicBoolean();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain(called, new AtomicReference<>()));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(called).isFalse();
    }

    private static MockHttpServletRequest post(String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhook");
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static FilterChain chain(AtomicBoolean called, AtomicReference<byte[]> replayed) {
        return (request, response) -> {
            called.set(true);
            if (request instanceof jakarta.servlet.http.HttpServletRequest httpRequest) {
                replayed.set(httpRequest.getInputStream().readAllBytes());
            }
        };
    }

    private static String signature(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
