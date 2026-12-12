package sasps.monitor.readers;

import oshi.SystemInfo;
import oshi.hardware.GlobalMemory;

public class OshiRamTotalReader implements RamTotalReader{
    private final GlobalMemory memory;
    public OshiRamTotalReader() {
        memory = new SystemInfo().getHardware().getMemory();
    }
    @Override
    public double readValue() {
        return memory.getTotal();
    }
}
