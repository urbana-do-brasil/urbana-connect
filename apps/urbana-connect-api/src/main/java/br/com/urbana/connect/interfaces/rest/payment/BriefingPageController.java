package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.briefing.BriefingAccessService;
import br.com.urbana.connect.application.briefing.BriefingProperties;
import br.com.urbana.connect.domain.briefing.model.PhotoPublication;
import br.com.urbana.connect.interfaces.rest.briefing.BriefingCookies;
import br.com.urbana.connect.interfaces.rest.briefing.ConditionalOnCustomerBriefingEnabled;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Locator-only briefing page. A forwarded link never renders the form: it
 * renders the WhatsApp proof shell until this browser has a verified session.
 */
@RestController
@ConditionalOnCustomerBriefingEnabled
public class BriefingPageController {
    private static final MediaType HTML = MediaType.parseMediaType("text/html;charset=UTF-8");
    private static final String PAGE_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self'; "
            + "form-action 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none'";

    private final BriefingAccessService access;
    private final BriefingProperties properties;
    private final String appHtml;
    private final String verifyHtml;

    public BriefingPageController(BriefingAccessService access, BriefingProperties properties) {
        this.access = access;
        this.properties = properties;
        this.appHtml = read("static/briefing-assets/app.html")
                .replace("{{PUBLICATION_VERSION}}", PhotoPublication.VERSION);
        this.verifyHtml = read("static/briefing-assets/verify.html");
    }

    @GetMapping(value = "/briefing/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> page(@PathVariable String token,
                                       @CookieValue(value = BriefingCookies.NAME, required = false)
                                       String presentedCookie) {
        String browser = BriefingCookies.valid(presentedCookie)
                ? presentedCookie : access.newBrowserToken();
        BriefingAccessService.PageView view = access.pageView(token);
        if (view.state() == BriefingAccessService.PageState.NOT_FOUND) {
            return html(HttpStatus.NOT_FOUND, "Briefing não encontrado",
                    "Este link não corresponde a uma contratação.");
        }
        if (view.state() != BriefingAccessService.PageState.RELEASED) {
            String title = view.state() == BriefingAccessService.PageState.REVIEW_PENDING
                    ? "Pagamento em análise" : "Briefing bloqueado";
            String message = view.state() == BriefingAccessService.PageState.REVIEW_PENDING
                    ? "O acesso ao briefing permanece bloqueado enquanto a equipe confere o pagamento."
                    : "O acesso será liberado após a confirmação integral do pagamento.";
            return html(HttpStatus.LOCKED, title, message);
        }
        boolean verified = access.hasSession(token, browser);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", PAGE_CSP)
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .header(HttpHeaders.SET_COOKIE, BriefingCookies.cookie(browser, properties).toString());
        return response.body(verified ? appHtml : verifyHtml);
    }

    private static ResponseEntity<String> html(HttpStatus status, String title, String message) {
        String html = "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + title + "</title></head><body><main><h1>" + title + "</h1><p>"
                + message + "</p></main></body></html>";
        return ResponseEntity.status(status)
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; base-uri 'none'; frame-ancestors 'none'")
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .body(html);
    }

    private static String read(String location) {
        try {
            return new ClassPathResource(location).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("missing briefing page resource: " + location, failure);
        }
    }
}
