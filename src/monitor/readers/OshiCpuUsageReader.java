package sasps.monitor.readers;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;

public class OshiCpuUsageReader implements CpuUsageReader{
    private final CentralProcessor processor;
    long[] previousCpuTicks;
    public OshiCpuUsageReader() {
        processor = new SystemInfo().getHardware().getProcessor();
        previousCpuTicks = processor.getSystemCpuLoadTicks();
    }
    @Override
    public double readPercent() {
        long[] currentTicks = processor.getSystemCpuLoadTicks();
        double load = processor.getSystemCpuLoadBetweenTicks(
                previousCpuTicks,
                currentTicks
        );
        previousCpuTicks = currentTicks;
        if (!Double.isFinite(load) || load < 0 || load > 1) {
            throw new IllegalStateException(
                    "CPU usage is currently unavailable");
        }
        return load * 100.0;
    }
}
