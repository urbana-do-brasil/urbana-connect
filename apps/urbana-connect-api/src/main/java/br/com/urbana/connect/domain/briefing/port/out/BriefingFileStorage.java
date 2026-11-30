package br.com.urbana.connect.domain.briefing.port.out;

import java.io.IOException;

/** Private object storage. Keys are server-generated and never expose a path. */
public interface BriefingFileStorage {
    boolean enabled();

    void store(String storageKey, byte[] bytes) throws IOException;

    byte[] load(String storageKey) throws IOException;

    void delete(String storageKey);

    /**
     * Exact, observable removal for retention. Unlike {@link #delete(String)},
     * an I/O failure is reported so the durable disposition can stay in a
     * retryable {@code DISPOSING} state instead of claiming success.
     */
    void deleteExact(String storageKey) throws IOException;
}
