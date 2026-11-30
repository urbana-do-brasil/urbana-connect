package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import br.com.urbana.connect.infrastructure.notice.LocatorCipher;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoBriefingLocatorVaultTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String ID = "locator:charge-1:unit-1";

    private final SpringDataBriefingLocatorRepository repository =
            mock(SpringDataBriefingLocatorRepository.class);
    private final LocatorCipher cipher =
            new LocatorCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final MongoBriefingLocatorVault vault = new MongoBriefingLocatorVault(repository, cipher);

    @Test
    void recordsAnEncryptedLocator() {
        vault.record("charge-1", "unit-1", "https://example.test/briefing", NOW);

        org.mockito.ArgumentCaptor<BriefingLocatorDocument> captor =
                org.mockito.ArgumentCaptor.forClass(BriefingLocatorDocument.class);
        verify(repository).insert(captor.capture());
        BriefingLocatorDocument document = captor.getValue();
        assertThat(document.getId()).isEqualTo(ID);
        assertThat(document.getChargeId()).isEqualTo("charge-1");
        assertThat(document.getContractingUnitId()).isEqualTo("unit-1");
        assertThat(document.getProtectedUrl()).doesNotContain("example.test");
        assertThat(document.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void aDuplicateLocatorKeepsTheFirstToken() {
        org.mockito.Mockito.doThrow(new DuplicateKeyException("duplicate"))
                .when(repository).insert(any(BriefingLocatorDocument.class));

        vault.record("charge-1", "unit-1", "https://example.test/briefing", NOW);

        verify(repository).insert(any(BriefingLocatorDocument.class));
    }

    @Test
    void aLocatorRequiresChargeUnitAndUrl() {
        assertThatThrownBy(() -> vault.record(" ", "unit-1", "https://example.test", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a locator requires charge, unit and URL");
        assertThatThrownBy(() -> vault.replace("charge-1", null, "https://example.test", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a locator requires charge, unit and URL");
    }

    @Test
    void replaceUpdatesAnExistingLocator() {
        BriefingLocatorDocument existing = new BriefingLocatorDocument();
        existing.setId(ID);
        when(repository.findById(ID)).thenReturn(Optional.of(existing));

        vault.replace("charge-1", "unit-1", "https://example.test/new", NOW);

        verify(repository).save(existing);
        assertThat(cipher.decrypt(existing.getProtectedUrl())).isEqualTo("https://example.test/new");
    }

    @Test
    void replaceCreatesTheDocumentWhenItDoesNotExistYet() {
        when(repository.findById(ID)).thenReturn(Optional.empty());

        vault.replace("charge-1", "unit-1", "https://example.test/new", NOW);

        org.mockito.ArgumentCaptor<BriefingLocatorDocument> captor =
                org.mockito.ArgumentCaptor.forClass(BriefingLocatorDocument.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(ID);
        assertThat(captor.getValue().getChargeId()).isEqualTo("charge-1");
    }

    @Test
    void eraseIgnoresBlankIdentifiersAndDeletesTheExactLocator() {
        vault.erase(" ", "unit-1");
        verify(repository, never()).deleteById(any());

        vault.erase("charge-1", "unit-1");
        verify(repository).deleteById(ID);
    }

    @Test
    void resolvesDecryptsAndToleratesMissingIdentifiers() {
        BriefingLocatorDocument document = new BriefingLocatorDocument();
        document.setProtectedUrl(cipher.encrypt("https://example.test/briefing"));
        when(repository.findById(ID)).thenReturn(Optional.of(document));

        assertThat(vault.resolve("charge-1", "unit-1"))
                .contains("https://example.test/briefing");
        assertThat(vault.resolve("", "unit-1")).isEmpty();
    }
}
