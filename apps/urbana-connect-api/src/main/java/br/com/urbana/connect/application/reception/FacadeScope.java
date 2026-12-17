package br.com.urbana.connect.application.reception;

import java.util.List;
import java.util.regex.Pattern;

public final class FacadeScope {
    private static final Pattern UNIT = Pattern.compile(
            "(?:fachada|muro|parede(?: externa)?)(?: (?:frontal|lateral|direit[ao]|esquerd[ao]|dos fundos|de frente|de trás))?(?: [1-9][0-9]*)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private FacadeScope() { }

    public static boolean applies(String service) {
        return "DECOR_FACHADA".equalsIgnoreCase(service);
    }

    public static boolean unresolved(String service, String environment) {
        return applies(service) && (environment == null || !UNIT.matcher(environment.strip()).matches());
    }

    static void requireUnit(String service, String environment) {
        if (unresolved(service, environment)) {
            throw new OrderToolException("FACADE_SCOPE_UNRESOLVED", "ASK_FOR_CLARIFICATION",
                    List.of("environment"),
                    "Confirme uma unidade por item (fachada, muro ou parede externa). "
                    + "Se houver dúvida, a arquiteta pode avaliar por aqui antes do pagamento.");
        }
    }
}
