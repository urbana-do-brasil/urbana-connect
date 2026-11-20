package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingProperties;
import org.springframework.http.ResponseCookie;

import java.util.regex.Pattern;

/** Browser-binding cookie. The database stores only its hash. */
public final class BriefingCookies {
    public static final String NAME = "BRIEFING_BROWSER";
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9_-]{20,128}");

    private BriefingCookies() {
    }

    public static boolean valid(String value) {
        return value != null && VALUE.matcher(value).matches();
    }

    public static ResponseCookie cookie(String value, BriefingProperties properties) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Strict")
                .path("/briefing")
                .maxAge(properties.getSessionTtl())
                .build();
    }
}
