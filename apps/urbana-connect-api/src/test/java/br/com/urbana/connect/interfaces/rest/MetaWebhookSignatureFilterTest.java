package br.com.urbana.connect.interfaces.rest;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class MetaWebhookSignatureFilterTest {
    private static final String SECRET = "meta-app-secret";
    private static final byte[] BODY = "{\"entry\":[]}".getBytes(StandardCharsets.UTF_8);

    @Test
    void ignoresMethodsAndPathsThatAreNotTheWebhook() {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, SECRET);

        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/webhook"))).isTrue();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/other"))).isTrue();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/webhook"))).isFalse();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/webhook/"))).isFalse();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/webhook;jsessionid=1")))
                .isFalse();
    }

    @Test
    void aDisabledFilterPassesEverythingThrough() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        new MetaWebhookSignatureFilter(false, "").doFilter(
                new MockHttpServletRequest("POST", "/api/webhook"), new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void aMissingSecretRejectsEveryWebhook() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new MetaWebhookSignatureFilter(true, " ").doFilter(
                new MockHttpServletRequest("POST", "/api/webhook"), response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void rejectsAMissingOrMalformedSignature() throws Exception {
        MetaWebhookSignatureFilter filter = new MetaWebhookSignatureFilter(true, SECRET);

        assertThat(rejects(filter, null)).isEqualTo(403);
        assertThat(rejects(filter, "sha1=abc")).isEqualTo(403);
        assertThat(rejects(filter, "sha256=not-hex")).isEqualTo(403);
        assertThat(rejects(filter, "sha256=" + "0".repeat(64))).isEqualTo(403);
    }

    @Test
    void acceptsAValidSignatureAndReplaysTheExactBody() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhook");
        request.setContent(BODY);
        request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, "sha256=" + hmacHex(BODY));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new MetaWebhookSignatureFilter(true, SECRET).doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isInstanceOf(jakarta.servlet.http.HttpServletRequest.class);
        assertThat(((jakarta.servlet.http.HttpServletRequest) chain.getRequest()).getInputStream()
                .readAllBytes()).isEqualTo(BODY);
    }

    private static int rejects(MetaWebhookSignatureFilter filter, String signature) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhook");
        request.setContent(BODY);
        if (signature != null) {
            request.addHeader(MetaWebhookSignatureFilter.SIGNATURE_HEADER, signature);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return response.getStatus();
    }

    private static String hmacHex(byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
}
