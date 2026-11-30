package br.com.urbana.connect.infrastructure.notice;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocatorCipherTest {

    @Test
    void roundTripsWithoutStoringThePlaintextUrl() {
        LocatorCipher cipher = new LocatorCipher(key());
        String url = "https://briefing.urbana.test/briefing/opaque-token-123";

        String protectedValue = cipher.encrypt(url);

        assertThat(protectedValue).doesNotContain("briefing", "opaque-token", url);
        assertThat(cipher.decrypt(protectedValue)).isEqualTo(url);
    }

    @Test
    void rejectsTamperingAndMissingKeys() {
        LocatorCipher cipher = new LocatorCipher(key());
        String protectedValue = cipher.encrypt("https://briefing.urbana.test/briefing/one");
        char changed = protectedValue.charAt(protectedValue.length() - 2) == 'A' ? 'B' : 'A';
        String tampered = protectedValue.substring(0, protectedValue.length() - 2)
                + changed + protectedValue.charAt(protectedValue.length() - 1);

        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("authentication");
        assertThatThrownBy(() -> new LocatorCipher(""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("locator-key");
        assertThatThrownBy(() -> new LocatorCipher(Base64.getEncoder()
                .encodeToString(new byte[8])))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32-byte");
    }

    private static String key() {
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) index;
        }
        return Base64.getEncoder().encodeToString(key);
    }
}
