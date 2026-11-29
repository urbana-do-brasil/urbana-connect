package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;

import java.util.Locale;
import java.util.Optional;

/** The four official forms approved for MVP 1.0. */
public final class BriefingFormPolicy {
    private static final BriefingFormRequirements MVP = new BriefingFormRequirements(
            1, 10, 10, false, true);

    private BriefingFormPolicy() {
    }

    public static Optional<BriefingFormRequirements> requirementsFor(String serviceType) {
        if (serviceType == null) {
            return Optional.empty();
        }
        return switch (serviceType.toUpperCase(Locale.ROOT)) {
            case "DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA" ->
                    Optional.of(MVP);
            default -> Optional.empty();
        };
    }
}
