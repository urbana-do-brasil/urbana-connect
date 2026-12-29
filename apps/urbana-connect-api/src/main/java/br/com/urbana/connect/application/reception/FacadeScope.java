package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.FacadeBudget;

import java.util.List;

public final class FacadeScope {
    private FacadeScope() { }

    public static boolean applies(String service) {
        return FacadeBudget.applies(service);
    }

    public static boolean unresolved(String service, String environment) {
        return FacadeBudget.unresolved(service, environment);
    }

    public static void requireUnit(String service, String environment) {
        if (unresolved(service, environment)) {
            throw new OrderToolException("FACADE_SCOPE_UNRESOLVED", "ASK_FOR_CLARIFICATION",
                    List.of("environment"),
                    "Confirme uma unidade por item (fachada, muro ou parede externa). "
                    + "Se houver dúvida de escopo, a arquiteta avalia por aqui, neste mesmo WhatsApp, "
                    + "antes do pagamento e sem exigir a ficha.");
        }
    }
}
