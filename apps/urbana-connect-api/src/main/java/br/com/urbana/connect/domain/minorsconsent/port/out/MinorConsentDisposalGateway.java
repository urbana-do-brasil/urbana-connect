package br.com.urbana.connect.domain.minorsconsent.port.out;

public interface MinorConsentDisposalGateway {
    /** Removes private consent records for the unit, keeping only minimal acceptance evidence. */
    void disposeForUnit(String contractingUnitId);
}
