package br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.scheduling.model.ApprovedBriefingCandidate;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.BriefingDraftDocument;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;

/**
 * Read-only projection over the briefing review collection. It never changes
 * the review state; the scheduling handoff keeps its own lifecycle.
 */
public final class MongoApprovedBriefingReader implements ApprovedBriefingReader {
    private final MongoTemplate template;

    public MongoApprovedBriefingReader(MongoTemplate template) {
        this.template = template;
    }

    @Override
    public List<ApprovedBriefingCandidate> findApproved() {
        Query query = Query.query(Criteria.where("status").is(BriefingDraft.APPROVED));
        query.with(Sort.by(Sort.Direction.ASC, "reviewedAt", "_id"));
        return template.find(query, BriefingDraftDocument.class).stream()
                .map(this::toCandidate)
                .toList();
    }

    @Override
    public boolean isApprovedAtRevision(String briefingId, long briefingRevision) {
        if (briefingId == null || briefingId.isBlank()) {
            return false;
        }
        Query query = Query.query(Criteria.where("_id").is(briefingId)
                .and("status").is(BriefingDraft.APPROVED)
                .and("revision").is(briefingRevision));
        return template.exists(query, BriefingDraftDocument.class);
    }

    private ApprovedBriefingCandidate toCandidate(BriefingDraftDocument document) {
        return new ApprovedBriefingCandidate(document.getId(), document.getRevision(),
                document.getChargeId(), document.getContractingUnitId(), document.getConversationId(),
                document.getContactId(), document.getArchitectId(), document.getServiceType(),
                document.getEnvironmentName(), document.getReviewedAt());
    }
}
