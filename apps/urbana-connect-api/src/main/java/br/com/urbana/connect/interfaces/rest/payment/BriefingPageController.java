package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.payment.BriefingPageService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Minimal briefing shell. This slice deliberately exposes no briefing content,
 * forms, inputs or uploads; T04 owns the form.
 */
@RestController
@ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
public class BriefingPageController {
    private static final MediaType HTML = MediaType.parseMediaType("text/html;charset=UTF-8");

    private final BriefingPageService service;

    public BriefingPageController(BriefingPageService service) {
        this.service = service;
    }

    @GetMapping(value = "/briefing/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> page(@PathVariable String token) {
        BriefingPageService.BriefingView view = service.view(token);
        if (!view.found()) {
            return response(HttpStatus.NOT_FOUND, "Briefing não encontrado",
                    "Este link não corresponde a uma contratação.");
        }
        if (view.released()) {
            return response(HttpStatus.OK, "Pagamento confirmado",
                    "O pagamento integral foi confirmado. O formulário do briefing será disponibilizado "
                            + "nesta página em uma próxima etapa.");
        }
        if (view.reviewPending()) {
            return response(HttpStatus.LOCKED, "Pagamento em análise",
                    "O acesso ao briefing permanece bloqueado enquanto a equipe confere o pagamento.");
        }
        return response(HttpStatus.LOCKED, "Briefing bloqueado",
                "O acesso será liberado após a confirmação integral do pagamento.");
    }

    private static ResponseEntity<String> response(HttpStatus status, String title, String message) {
        String html = "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + title + "</title></head><body><main><h1>" + title + "</h1><p>"
                + message + "</p></main></body></html>";
        return ResponseEntity.status(status)
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy",
                        "default-src 'none'; base-uri 'none'; frame-ancestors 'none'")
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .body(html);
    }
}
