package jp.nikukiu.thatmap;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class FolderSettings {
    private static final System.Logger LOG = System.getLogger(FolderSettings.class.getName());
    private final Path location;

    FolderSettings() {
        String localAppData = System.getenv("LOCALAPPDATA");
        Path directory = localAppData == null || localAppData.isBlank()
                ? Path.of(System.getProperty("user.home"), ".thatmap")
                : Path.of(localAppData, "ThatMap");
        location = directory.resolve("last-folder.txt");
    }

    Path load() {
        try {
            Path folder = Path.of(Files.readString(location));
            return folder.isAbsolute() ? folder : null;
        } catch (IOException | InvalidPathException | SecurityException ex) {
            return null;
        }
    }

    void save(Path folder) {
        Path pending = null;
        try {
            Files.createDirectories(location.getParent());
            pending = Files.createTempFile(location.getParent(), "last-folder-", ".tmp");
            Files.writeString(pending, folder.toString());
            try {
                Files.move(pending, location, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(pending, location, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | SecurityException ex) {
            LOG.log(System.Logger.Level.WARNING, "Could not save the last world folder", ex);
        } finally {
            if (pending != null) {
                try {
                    Files.deleteIfExists(pending);
                } catch (IOException | SecurityException ex) {
                    LOG.log(System.Logger.Level.WARNING, "Could not remove temporary folder settings", ex);
                }
            }
        }
    }
}
