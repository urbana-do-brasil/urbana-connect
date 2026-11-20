package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;

import java.util.Optional;

public interface BriefingDraftGateway {
    Optional<BriefingDraft> findById(String id);

    Optional<BriefingDraft> findByContractingUnitId(String contractingUnitId);

    BriefingDraft save(BriefingDraft draft);
}
