package br.com.urbana.connect.domain.notice.port.out;

import java.time.Instant;
import java.util.Optional;

/**
 * Encrypted, durable locator seam. The briefing URL is stored only as
 * ciphertext and is resolved only when a notice is actually being sent. The
 * link is a locator and never authorizes briefing content by possession.
 */
public interface BriefingLocatorVault {
    void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now);

    Optional<String> resolve(String chargeId, String contractingUnitId);

    /**
     * Replaces the locator after an explicit customer reissue rotated the
     * charge hash. Unlike {@link #record}, this is allowed to overwrite the
     * encrypted copy so a pending notice cannot keep an invalidated link.
     */
    default void replace(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
        record(chargeId, contractingUnitId, briefingUrl, now);
    }

    /**
     * Exact, idempotent removal for one unit's encrypted locator. It is used
     * only after a matching retention tombstone wins; it never purges another
     * charge or unit.
     */
    default void erase(String chargeId, String contractingUnitId) {
        // Existing adapters stay source-compatible; the production vault
        // overrides this with an exact delete.
    }
}
