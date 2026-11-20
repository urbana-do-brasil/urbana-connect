package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;

import java.util.List;
import java.util.Optional;

public interface BriefingAttachmentGateway {
    BriefingAttachment save(BriefingAttachment attachment);

    Optional<BriefingAttachment> findById(String id);

    Optional<BriefingAttachment> findByIdAndBriefingId(String id, String briefingId);

    List<BriefingAttachment> findByBriefingId(String briefingId);

    long countByBriefingIdAndKind(String briefingId, String kind);
}
