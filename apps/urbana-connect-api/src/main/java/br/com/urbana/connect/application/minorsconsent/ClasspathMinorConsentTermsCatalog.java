package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Reads one immutable classpath term. A version change must be a new resource
 * (and a new configured version); silently editing an accepted term would
 * change its hash and make every previous acceptance stale.
 */
public final class ClasspathMinorConsentTermsCatalog implements MinorConsentTermsCatalog {
    private final MinorConsentTerms terms;

    public ClasspathMinorConsentTermsCatalog(String version, String location) {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(location, "location");
        String text;
        try {
            text = new ClassPathResource(location).getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException failure) {
            throw new IllegalStateException("missing minors consent term resource: " + location, failure);
        }
        if (text.isBlank() || text.contains("[inserir")) {
            throw new IllegalStateException("minors consent term is incomplete: " + location);
        }
        this.terms = MinorConsentTerms.of(version, text);
    }

    @Override
    public MinorConsentTerms current() {
        return terms;
    }
}
