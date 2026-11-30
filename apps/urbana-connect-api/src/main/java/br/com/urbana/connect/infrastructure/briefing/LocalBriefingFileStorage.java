package br.com.urbana.connect.infrastructure.briefing;

import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Local private storage. Disabled when no directory is configured. The
 * server-generated key is never derived from a customer filename.
 */
public final class LocalBriefingFileStorage implements BriefingFileStorage {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._-]{1,120}");
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE);
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private final Path root;

    public LocalBriefingFileStorage(String directory) {
        if (directory == null || directory.isBlank()) {
            this.root = null;
            return;
        }
        try {
            Path configured = Path.of(directory.trim()).toAbsolutePath().normalize();
            Files.createDirectories(configured);
            try {
                Files.setPosixFilePermissions(configured, DIRECTORY_PERMISSIONS);
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems keep the JVM defaults.
            }
            this.root = configured;
        } catch (IOException failure) {
            throw new IllegalStateException("unable to initialize private briefing storage", failure);
        }
    }

    @Override
    public boolean enabled() {
        return root != null;
    }

    @Override
    public void store(String storageKey, byte[] bytes) throws IOException {
        Path target = resolve(storageKey);
        Path temporary = target.resolveSibling(target.getFileName() + ".part");
        Files.write(temporary, bytes);
        try {
            Files.setPosixFilePermissions(temporary, FILE_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystems keep the JVM defaults.
        }
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public byte[] load(String storageKey) throws IOException {
        return Files.readAllBytes(resolve(storageKey));
    }

    @Override
    public void delete(String storageKey) {
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (IOException | RuntimeException ignored) {
            // Best-effort cleanup after a failed metadata write.
        }
    }

    @Override
    public void deleteExact(String storageKey) throws IOException {
        Files.deleteIfExists(resolve(storageKey));
    }

    private Path resolve(String storageKey) {
        if (root == null) {
            throw new IllegalStateException("private briefing storage is disabled");
        }
        if (storageKey == null || !KEY.matcher(storageKey).matches()) {
            throw new IllegalArgumentException("invalid briefing storage key");
        }
        Path resolved = root.resolve(storageKey).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("invalid briefing storage key");
        }
        return resolved;
    }
}
