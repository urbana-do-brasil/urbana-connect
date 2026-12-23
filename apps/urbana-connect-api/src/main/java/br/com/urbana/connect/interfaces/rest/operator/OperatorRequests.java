package br.com.urbana.connect.interfaces.rest.operator;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Iterator;
import java.util.Set;

final class OperatorRequests {
    private OperatorRequests() {
    }

    static boolean hasOnlyFields(JsonNode body, String... allowed) {
        if (body == null || !body.isObject()) {
            return false;
        }
        Set<String> allowedFields = Set.of(allowed);
        Iterator<String> names = body.fieldNames();
        while (names.hasNext()) {
            if (!allowedFields.contains(names.next())) {
                return false;
            }
        }
        return true;
    }

    static String text(JsonNode body, String field) {
        if (body == null) {
            return null;
        }
        JsonNode value = body.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
