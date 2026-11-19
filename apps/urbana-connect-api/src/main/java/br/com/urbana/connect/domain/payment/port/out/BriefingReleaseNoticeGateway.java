package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;

import java.util.Optional;

public interface BriefingReleaseNoticeGateway {
    BriefingReleaseNotice recordIfAbsent(BriefingReleaseNotice notice);

    Optional<BriefingReleaseNotice> findByChargeId(String chargeId);

    long countByChargeId(String chargeId);
}
