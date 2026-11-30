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

    long countByBriefingIdAndQuestionId(String briefingId, String questionId);

    /**
     * Conditional in-place replacement of one attachment slot. The update
     * only succeeds when the identifier, briefing, version and current storage
     * key all still match, so an unrequested or concurrent replacement cannot
     * overwrite a file that changed after the caller read it.
     */
    Optional<BriefingAttachment> replace(String id, long expectedVersion, String expectedStorageKey,
                                         BriefingAttachment replacement);

    /** Exact removal for retention; never removes an attachment of another briefing. */
    boolean deleteByIdAndBriefingId(String id, String briefingId);
}
