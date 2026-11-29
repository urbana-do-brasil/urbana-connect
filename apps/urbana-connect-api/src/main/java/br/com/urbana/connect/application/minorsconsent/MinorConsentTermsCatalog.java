package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;

/** Supplies the exact version and text the guardian must read before accepting. */
public interface MinorConsentTermsCatalog {
    MinorConsentTerms current();
}
