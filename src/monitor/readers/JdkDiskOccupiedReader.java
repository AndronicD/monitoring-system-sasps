package sasps.monitor.readers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public class JdkDiskOccupiedReader implements DiskOccupiedReader {
    private final Path path;

    public JdkDiskOccupiedReader(Path path) {
        this.path = Objects.requireNonNull(path);
    }

    @Override
    public double readValue() throws IOException {
        var store = Files.getFileStore(path);
        return store.getTotalSpace() - store.getUnallocatedSpace();
    }
}
