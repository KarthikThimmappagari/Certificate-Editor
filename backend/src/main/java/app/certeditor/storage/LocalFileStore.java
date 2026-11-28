package app.certeditor.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Files on a local disk or mounted volume (local runs, single-server installs with backed-up volumes). */
public class LocalFileStore implements FileStore {
    private final Path root;

    public LocalFileStore(String dir) {
        this.root = Path.of(dir).toAbsolutePath().normalize();
        try { Files.createDirectories(root); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private Path resolve(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root) || key.contains("..")) throw new IllegalArgumentException("Bad storage key");
        return p;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        try {
            Path p = resolve(key);
            Files.createDirectories(p.getParent());
            Path tmp = Files.createTempFile(p.getParent(), ".up", ".tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] get(String key) {
        try { return Files.readAllBytes(resolve(key)); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override
    public void delete(String key) {
        try { Files.deleteIfExists(resolve(key)); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override
    public boolean healthy() { return Files.isWritable(root); }
}
