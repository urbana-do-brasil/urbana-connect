package br.com.urbana.connect.domain.briefing.model;

/**
 * Declared requirements for one service. Only the first MVP service is
 * intentionally enabled here; other catalog services remain for later slices.
 */
public record BriefingFormRequirements(
        int minPhotos,
        int maxPhotos,
        int maxVideos,
        boolean videoRequired,
        boolean measurementsRequired) {

    public BriefingFormRequirements {
        if (minPhotos < 0 || maxPhotos < minPhotos || maxVideos < 0) {
            throw new IllegalArgumentException("invalid briefing attachment requirements");
        }
    }
}
