package sasps.monitor.readers;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;

public class OshiCpuThreadsReader implements CpuThreadsReader {
    private final CentralProcessor processor = new SystemInfo().getHardware().getProcessor();

    @Override
    public double readValue() {
        return processor.getLogicalProcessorCount();
    }
}
