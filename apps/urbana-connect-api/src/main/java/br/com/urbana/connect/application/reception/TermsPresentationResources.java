package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.DomainToolInvocation;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocationStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Extracts the terms resource from the safe tool payload shapes. */
final class TermsPresentationResources {
    static final String LOCAL_VERSION = "2026-12-01";

    private TermsPresentationResources() {
    }

    static String resource(Object payload) {
        if (!(payload instanceof Map<?, ?> map)) {
            return null;
        }
        Object value = map.get("url");
        if (value == null || value.toString().isBlank()) {
            value = map.get("termsUrl");
        }
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    static Optional<DomainToolInvocation> latest(List<DomainToolInvocation> ledger) {
        return ledger.stream()
                .filter(value -> value.toolName() == DomainToolName.PREPARE_TERMS
                        || value.toolName() == DomainToolName.PREPARE_ORDER_PAYMENT)
                .filter(value -> value.status() == DomainToolInvocationStatus.SUCCEEDED)
                .reduce((first, last) -> last);
    }

    static String withQuote(Object payload, String message) {
        String url = resource(payload);
        if (url != null && message.contains(url) && payload instanceof Map<?, ?> result
                && includesFacade(result) && result.get("customerMessage") instanceof String canonical
                && canonical.contains(url)) {
            return canonical;
        }
        return message;
    }

    static boolean disclosed(Object payload, String service, String message) {
        String url = resource(payload);
        if (url == null || message == null || !message.contains(url)) {
            return false;
        }
        Map<?, ?> result = (Map<?, ?>) payload;
        if (!FacadeScope.applies(service) && !includesFacade(result)) {
            return true;
        }
        return result.get("summary") instanceof String summary
                && !summary.isBlank() && message.contains(summary);
    }

    private static boolean includesFacade(Map<?, ?> result) {
        return result.get("items") instanceof List<?> items && items.stream()
                .anyMatch(item -> item instanceof Map<?, ?> line
                        && FacadeScope.applies(String.valueOf(line.get("serviceType"))));
    }

    static String version(String resource) {
        return resource.endsWith("-" + LOCAL_VERSION + ".pdf") ? LOCAL_VERSION : null;
    }
}
