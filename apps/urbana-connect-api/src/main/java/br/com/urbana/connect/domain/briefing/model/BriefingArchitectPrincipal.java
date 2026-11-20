package br.com.urbana.connect.domain.briefing.model;

import java.util.Objects;

/** The authenticated architect principal; never derived from a customer link. */
public record BriefingArchitectPrincipal(String id, String displayName) {

    public BriefingArchitectPrincipal {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("principal id must not be blank");
        }
        displayName = displayName == null || displayName.isBlank() ? id : displayName;
    }

    public boolean responsibleFor(BriefingDraft draft) {
        return draft != null && Objects.equals(id, draft.architectId());
    }
}
