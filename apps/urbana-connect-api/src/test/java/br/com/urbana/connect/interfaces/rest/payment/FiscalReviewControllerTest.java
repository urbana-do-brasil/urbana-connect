package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.payment.FiscalReviewService;
import org.junit.jupiter.api.Test;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FiscalReviewControllerTest {
    @Test
    void acceptsTheConfiguredBearerAndUsesNoStore() {
        FiscalReviewService service = mock(FiscalReviewService.class);
        when(service.pending()).thenReturn(List.of(new FiscalReviewService.Pending("profile-1", "529.***.***-25")));
        FiscalReviewController controller = new FiscalReviewController(service, "finance-secret");

        ResponseEntity<?> response = controller.pending("Bearer finance-secret");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo(CacheControl.noStore().getHeaderValue());
        assertThat(response.getBody()).isEqualTo(List.of(new FiscalReviewService.Pending("profile-1", "529.***.***-25")));
    }

    @Test
    void refusesMissingInvalidAndBlankConfiguredTokens() {
        FiscalReviewService service = mock(FiscalReviewService.class);
        FiscalReviewController configured = new FiscalReviewController(service, "finance-secret");

        for (String authorization : new String[]{null, "", "Bearer", "Bearer wrong", "Bearer finance-secret "}) {
            assertThatThrownBy(() -> configured.pending(authorization))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode().value())
                            .isEqualTo(403));
        }
        FiscalReviewController blank = new FiscalReviewController(service, "  ");
        assertThatThrownBy(() -> blank.pending("Bearer   "))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode().value())
                        .isEqualTo(403));
        verifyNoInteractions(service);
    }
}
