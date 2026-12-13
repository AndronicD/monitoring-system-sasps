package sasps.monitor.readers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public class JdkDiskSizeReader implements DiskSizeReader {
    private final Path path;

    public JdkDiskSizeReader(Path path) {
        this.path = Objects.requireNonNull(path);
    }

    @Override
    public double readValue() throws IOException {
        return Files.getFileStore(path).getTotalSpace();
    }
}
