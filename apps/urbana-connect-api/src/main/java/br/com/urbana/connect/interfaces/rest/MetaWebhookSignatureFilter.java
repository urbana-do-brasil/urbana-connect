package br.com.urbana.connect.interfaces.rest;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Verifies Meta's X-Hub-Signature-256 over the exact raw request bytes before
 * the webhook is parsed, persisted, mapped to a contact address, or consumed by
 * the WhatsApp proof verifier.
 *
 * <p>The filter is registered only when private briefing authentication is
 * enabled. If its separately configured Meta App Secret is missing, every
 * webhook request is rejected before any side effect. It never logs the secret,
 * signature, body, phone number, or OTP.</p>
 */
public final class MetaWebhookSignatureFilter extends OncePerRequestFilter implements Ordered {
    static final String SIGNATURE_HEADER = "X-Hub-Signature-256";
    private static final String SIGNATURE_PREFIX = "sha256=";
    private static final Pattern HEX_SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    private final boolean required;
    private final String appSecret;

    public MetaWebhookSignatureFilter(boolean required, String appSecret) {
        this.required = required;
        this.appSecret = appSecret == null ? "" : appSecret;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        int pathParameter = path.indexOf(';');
        if (pathParameter >= 0) {
            path = path.substring(0, pathParameter);
        }
        boolean isWebhookPath = "/api/webhook".equals(path) || "/api/webhook/".equals(path);
        return !"POST".equalsIgnoreCase(request.getMethod()) || !isWebhookPath;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!required) {
            filterChain.doFilter(request, response);
            return;
        }
        if (appSecret.isBlank()) {
            reject(response);
            return;
        }
        byte[] body;
        try {
            body = request.getInputStream().readAllBytes();
        } catch (IOException unreadable) {
            reject(response);
            return;
        }
        if (!validSignature(request.getHeader(SIGNATURE_HEADER), body, appSecret)) {
            reject(response);
            return;
        }
        filterChain.doFilter(new CachedBodyRequest(request, body), response);
    }

    private static boolean validSignature(String header, byte[] body, String secret) {
        if (header == null || !header.startsWith(SIGNATURE_PREFIX)) {
            return false;
        }
        String hex = header.substring(SIGNATURE_PREFIX.length());
        if (!HEX_SHA256.matcher(hex).matches()) {
            return false;
        }
        byte[] expected = HexFormat.of().parseHex(hex.toLowerCase(Locale.ROOT));
        return MessageDigest.isEqual(hmacSha256(body, secret), expected);
    }

    private static byte[] hmacSha256(byte[] body, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(body);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HmacSHA256 is required", unavailable);
        }
    }

    private static void reject(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentLength(0);
    }

    /** Replays the exact bytes that were validated to the JSON body parser. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        private CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body.clone();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] bytes, int offset, int length) {
                    return source.read(bytes, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    // The webhook is consumed synchronously by the MVC dispatcher.
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null || encoding.isBlank()
                    ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
