package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingCharge;

import java.util.Optional;

/**
 * Future independent-unit seam (#71): this gateway resolves the released
 * charge that a briefing locator points to and projects its contracting unit.
 * It must never be used as an authentication shortcut by itself.
 */
public interface BriefingChargeGateway {
    Optional<BriefingCharge> findByTokenHash(String tokenHash);

    Optional<BriefingCharge> findByChargeId(String chargeId);
}
