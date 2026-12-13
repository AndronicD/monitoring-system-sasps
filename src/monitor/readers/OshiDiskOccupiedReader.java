package sasps.monitor.readers;

import java.util.Objects;
import oshi.software.os.OSFileStore;

public class OshiDiskOccupiedReader implements DiskOccupiedReader {
    private final OSFileStore store;

    public OshiDiskOccupiedReader(OSFileStore store) {
        this.store = Objects.requireNonNull(store);
    }

    @Override
    public double readValue() {
        if (!store.updateAttributes()) {
            throw new IllegalStateException("Disk file store is currently unavailable: " + store.getMount());
        }
        return store.getTotalSpace() - store.getFreeSpace();
    }
}
