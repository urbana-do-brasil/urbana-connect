package br.com.urbana.connect.domain.reception.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Budget rules for Decor Fachada, kept apart from the conversational profile
 * and handoff transport. Each resolved unit is priced from the approved
 * catalog amount supplied by the caller; ambiguous scope never produces a
 * quote, and the disclosure always shows quantity, unit price and total.
 */
public final class FacadeBudget {
    public static final String SERVICE_TYPE = "DECOR_FACHADA";

    private static final Pattern UNIT = Pattern.compile(
            "(?:fachada|muro|parede externa)(?: (?:frontal|lateral|direit[ao]|esquerd[ao]|dos fundos|de frente|de trás))?(?: [1-9][0-9]*)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private FacadeBudget() {
    }

    public static boolean applies(String serviceType) {
        return SERVICE_TYPE.equalsIgnoreCase(serviceType);
    }

    public static boolean resolvedUnit(String environment) {
        return environment != null && UNIT.matcher(environment.strip()).matches();
    }

    public static boolean unresolved(String serviceType, String environment) {
        return applies(serviceType) && !resolvedUnit(environment);
    }

    public record Line(String serviceType, String environment, BigDecimal amount) {
        public Line {
            Objects.requireNonNull(amount, "amount");
        }
    }

    public record Quote(int units, BigDecimal unitAmount, BigDecimal total) {
        public Quote {
            if (units < 1) {
                throw new IllegalArgumentException("a facade quote requires at least one unit");
            }
            Objects.requireNonNull(unitAmount, "unitAmount");
            unitAmount = unitAmount.setScale(2, RoundingMode.HALF_UP);
            if (unitAmount.signum() <= 0) {
                throw new IllegalArgumentException("a facade quote requires a positive unit amount");
            }
            BigDecimal expected = unitAmount.multiply(BigDecimal.valueOf(units))
                    .setScale(2, RoundingMode.HALF_UP);
            if (total == null) {
                total = expected;
            } else if (total.compareTo(expected) != 0) {
                throw new IllegalArgumentException("facade total must match units times unit amount");
            }
        }

        public static Quote of(int units, BigDecimal unitAmount) {
            return new Quote(units, unitAmount, null);
        }

        public String disclosure() {
            return "Decor Fachada: " + units + " × R$ " + format(unitAmount)
                    + " = R$ " + format(total);
        }
    }

    /** Returns one uniform quote when the lines contain only priced Fachada units. */
    public static Optional<Quote> quote(List<Line> lines) {
        if (lines == null || lines.isEmpty()) {
            return Optional.empty();
        }
        List<Line> facade = lines.stream().filter(line -> applies(line.serviceType())).toList();
        if (facade.isEmpty()
                || facade.stream().anyMatch(line -> !resolvedUnit(line.environment()))) {
            return Optional.empty();
        }
        BigDecimal unitAmount = facade.getFirst().amount().setScale(2, RoundingMode.HALF_UP);
        if (facade.stream().anyMatch(line -> line.amount().compareTo(unitAmount) != 0)) {
            return Optional.empty();
        }
        return Optional.of(Quote.of(facade.size(), unitAmount));
    }

    private static String format(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }
}
