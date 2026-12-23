package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorLegacyAttendanceReconciliation;
import br.com.urbana.connect.application.operator.OperatorLegacyAttendanceReconciliation.ReconciliationReceipt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Isolated, default-off administrative reconciliation for legacy human
 * attendances without an identifiable operator. It requires its own bearer
 * credential, separate from the panel session and from the legacy shared
 * token, and never accepts or returns conversation content.
 */
@RestController
@RequestMapping("/api/operator/admin/legacy-attendance")
@ConditionalOnProperty(name = {"operator.identity.enabled", "operator.legacy-reconciliation.enabled"},
        havingValue = "true")
public class OperatorLegacyReconciliationController {
    private final OperatorLegacyAttendanceReconciliation reconciliation;
    private final String expectedToken;
    private final String principalId;

    public OperatorLegacyReconciliationController(
            OperatorLegacyAttendanceReconciliation reconciliation,
            @Value("${operator.legacy-reconciliation.token:}") String expectedToken,
            @Value("${operator.legacy-reconciliation.principal-id:legacy-reconciliation}")
            String principalId) {
        this.reconciliation = reconciliation;
        this.expectedToken = expectedToken == null ? "" : expectedToken.trim();
        this.principalId = principalId == null || principalId.isBlank()
                ? "legacy-reconciliation" : principalId.trim();
    }

    @PostMapping("/reconcile")
    ResponseEntity<?> reconcile(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) {
            return response(HttpStatus.UNAUTHORIZED).body(Map.of("error", "admin_required"));
        }
        try {
            ReconciliationReceipt receipt = reconciliation.reconcile(principalId);
            return response(HttpStatus.OK)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(receipt);
        } catch (RuntimeException failure) {
            return response(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "reconcile_failed"));
        }
    }

    private boolean authorized(String authorization) {
        if (expectedToken.isBlank() || authorization == null
                || !authorization.startsWith("Bearer ")) {
            return false;
        }
        String presented = authorization.substring("Bearer ".length()).trim();
        return !presented.isBlank() && MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity.BodyBuilder response(HttpStatus status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store");
    }
}
