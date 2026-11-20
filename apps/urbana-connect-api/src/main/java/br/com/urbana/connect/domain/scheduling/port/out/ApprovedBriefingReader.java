package br.com.urbana.connect.domain.scheduling.port.out;

import br.com.urbana.connect.domain.scheduling.model.ApprovedBriefingCandidate;

import java.util.List;

/**
 * Read-only projection of approved briefing revisions. The review aggregate
 * remains owned by the briefing slice; scheduling only materializes its own
 * handoff from the public approved state.
 */
public interface ApprovedBriefingReader {

    List<ApprovedBriefingCandidate> findApproved();

    boolean isApprovedAtRevision(String briefingId, long briefingRevision);
}
