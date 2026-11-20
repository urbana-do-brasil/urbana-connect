package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.infrastructure.notice.LocatorCipher;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.Optional;

public final class MongoBriefingLocatorVault implements BriefingLocatorVault {
    private final SpringDataBriefingLocatorRepository repository;
    private final LocatorCipher cipher;

    public MongoBriefingLocatorVault(SpringDataBriefingLocatorRepository repository,
                                     LocatorCipher cipher) {
        this.repository = repository;
        this.cipher = cipher;
    }

    @Override
    public void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
        if (chargeId == null || chargeId.isBlank() || contractingUnitId == null
                || contractingUnitId.isBlank() || briefingUrl == null || briefingUrl.isBlank()) {
            throw new IllegalArgumentException("a locator requires charge, unit and URL");
        }
        BriefingLocatorDocument document = new BriefingLocatorDocument();
        document.setId(idFor(chargeId, contractingUnitId));
        document.setChargeId(chargeId);
        document.setContractingUnitId(contractingUnitId);
        document.setProtectedUrl(cipher.encrypt(briefingUrl));
        document.setCreatedAt(now == null ? Instant.now() : now);
        try {
            repository.insert(document);
        } catch (DuplicateKeyException firstTokenWins) {
            // A charge token is issued once. Re-recording must never replace
            // the locator that the current charge hash resolves.
        }
    }

    @Override
    public void replace(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
        if (chargeId == null || chargeId.isBlank() || contractingUnitId == null
                || contractingUnitId.isBlank() || briefingUrl == null || briefingUrl.isBlank()) {
            throw new IllegalArgumentException("a locator requires charge, unit and URL");
        }
        BriefingLocatorDocument document = repository.findById(idFor(chargeId, contractingUnitId))
                .orElseGet(BriefingLocatorDocument::new);
        document.setId(idFor(chargeId, contractingUnitId));
        document.setChargeId(chargeId);
        document.setContractingUnitId(contractingUnitId);
        document.setProtectedUrl(cipher.encrypt(briefingUrl));
        document.setCreatedAt(now == null ? Instant.now() : now);
        repository.save(document);
    }

    @Override
    public void erase(String chargeId, String contractingUnitId) {
        if (chargeId == null || chargeId.isBlank() || contractingUnitId == null
                || contractingUnitId.isBlank()) {
            return;
        }
        repository.deleteById(idFor(chargeId, contractingUnitId));
    }

    @Override
    public Optional<String> resolve(String chargeId, String contractingUnitId) {
        if (chargeId == null || chargeId.isBlank() || contractingUnitId == null
                || contractingUnitId.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(idFor(chargeId, contractingUnitId))
                .map(document -> cipher.decrypt(document.getProtectedUrl()));
    }

    private static String idFor(String chargeId, String contractingUnitId) {
        return "locator:" + chargeId + ":" + contractingUnitId;
    }
}
