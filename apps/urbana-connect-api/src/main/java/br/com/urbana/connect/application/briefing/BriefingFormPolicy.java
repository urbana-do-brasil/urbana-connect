package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;

import java.util.Locale;
import java.util.Optional;

/**
 * The first MVP slice deliberately enables only Decor Interiores. The other
 * catalog services stay closed instead of presenting an unapproved form.
 */
public final class BriefingFormPolicy {
    private static final BriefingFormRequirements DECOR_INTERIORES = new BriefingFormRequirements(
            1, 5, 1, false, true);

    private BriefingFormPolicy() {
    }

    public static Optional<BriefingFormRequirements> requirementsFor(String serviceType) {
        if (serviceType == null) {
            return Optional.empty();
        }
        return "DECOR_INTERIORES".equals(serviceType.toUpperCase(Locale.ROOT))
                ? Optional.of(DECOR_INTERIORES) : Optional.empty();
    }
}
