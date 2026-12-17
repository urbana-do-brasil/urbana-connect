package br.com.urbana.connect.domain.briefing.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PhotoPublicationTest {
    @Test
    void consentCannotExtendToNewFilesReplacementsOrOtherTerms() {
        var original = photo("a", 0, null);
        var scope = PhotoPublication.scope(List.of(original, photo("ref", 0, "q1")));
        assertThat(scope).containsExactly("a:0");
        var consent = new PhotoPublication(true, PhotoPublication.VERSION, scope, Instant.EPOCH);
        assertThat(consent.appliesTo(scope)).isTrue();
        assertThat(consent.appliesTo(PhotoPublication.scope(List.of(photo("a", 1, null))))).isFalse();
        assertThat(consent.appliesTo(PhotoPublication.scope(List.of(original, photo("b", 0, null))))).isFalse();
        assertThat(new PhotoPublication(true, "old", scope, Instant.EPOCH).appliesTo(scope)).isFalse();
        assertThat(new PhotoPublication(true, PhotoPublication.VERSION, List.of(), Instant.EPOCH)
                .appliesTo(List.of())).isFalse();
    }

    private BriefingAttachment photo(String id, long version, String questionId) {
        return new BriefingAttachment(id, "draft", BriefingAttachmentKind.PHOTO, "key", "image/jpeg",
                120, Instant.EPOCH, version, questionId, List.of());
    }
}
