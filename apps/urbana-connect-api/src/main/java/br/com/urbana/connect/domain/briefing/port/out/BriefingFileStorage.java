package br.com.urbana.connect.domain.briefing.port.out;

import java.io.IOException;

/** Private object storage. Keys are server-generated and never expose a path. */
public interface BriefingFileStorage {
    boolean enabled();

    void store(String storageKey, byte[] bytes) throws IOException;

    byte[] load(String storageKey) throws IOException;

    void delete(String storageKey);
}
