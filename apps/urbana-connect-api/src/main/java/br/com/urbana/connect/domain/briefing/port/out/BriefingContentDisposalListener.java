package br.com.urbana.connect.domain.briefing.port.out;

import java.time.Instant;

/**
 * Narrow side-effect boundary fired after a durable {@code DISPOSING}
 * tombstone wins and before physical briefing deletion. Implementations must
 * be best effort and idempotent; the retention tombstone remains the authority
 * that blocks content access if a side effect fails.
 */
public interface BriefingContentDisposalListener {
    void onDisposing(String briefingId, String chargeId, String contractingUnitId, Instant now);
}
