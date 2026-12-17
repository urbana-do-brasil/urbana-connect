package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.List;

/** A separate decision for one exact set of environment photos in a briefing. */
public record PhotoPublication(boolean authorized, String termsVersion, List<String> photos, Instant decidedAt) {
    public static final String VERSION = "fotos-2026-12-17";

    public static List<String> scope(List<BriefingAttachment> files) {
        return files.stream()
                .filter(file -> file.kind() == BriefingAttachmentKind.PHOTO && file.questionId() == null)
                .map(file -> file.id() + ":" + file.version())
                .sorted().toList();
    }

    public boolean appliesTo(List<String> scope) {
        return authorized && VERSION.equals(termsVersion) && !scope.isEmpty() && scope.equals(photos);
    }
}
