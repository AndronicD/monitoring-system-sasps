package sasps.monitor.readers;

import oshi.SystemInfo;
import oshi.hardware.GlobalMemory;

public class OshiRamOccupiedReader implements RamOccupiedReader {
    private final GlobalMemory memory = new SystemInfo().getHardware().getMemory();

    @Override
    public double readValue() {
        long total = memory.getTotal();
        long available = memory.getAvailable();
        if (total < 0 || available < 0 || available > total) {
            throw new IllegalStateException("RAM occupied is currently unavailable");
        }
        return total - available;
    }
}
