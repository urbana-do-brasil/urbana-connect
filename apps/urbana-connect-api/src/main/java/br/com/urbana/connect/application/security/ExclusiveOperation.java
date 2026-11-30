package br.com.urbana.connect.application.security;

import java.util.function.Supplier;

public interface ExclusiveOperation {
    <T> T run(String key, Supplier<T> action);

    static String paymentKey(String contactId) {
        return "payment:" + contactId;
    }

    static String minorConsentKey(String unitId) {
        return "minor-consent:" + unitId;
    }

    static ExclusiveOperation unguarded() {
        return new ExclusiveOperation() {
            @Override
            public <T> T run(String key, Supplier<T> action) {
                return action.get();
            }
        };
    }
}
