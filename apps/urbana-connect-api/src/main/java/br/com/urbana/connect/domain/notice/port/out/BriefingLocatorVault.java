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
}
