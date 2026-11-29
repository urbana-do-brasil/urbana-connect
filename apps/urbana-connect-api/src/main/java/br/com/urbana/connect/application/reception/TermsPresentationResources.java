package br.com.urbana.connect.application.reception;

import java.util.Map;

/** Extracts the terms resource from the safe tool payload shapes. */
final class TermsPresentationResources {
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
}
