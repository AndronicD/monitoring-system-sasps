package sasps.monitor.readers;

import java.lang.management.ManagementFactory;

public class JdkRamOccupiedReader implements RamOccupiedReader {
    private final com.sun.management.OperatingSystemMXBean bean;

    public JdkRamOccupiedReader() {
        var bean = ManagementFactory.getOperatingSystemMXBean();
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean supportedBean)) {
            throw new IllegalStateException("RAM occupied is unavailable through this method");
        }
        this.bean = supportedBean;
    }

    @Override
    public double readValue() {
        long total = bean.getTotalMemorySize();
        long free = bean.getFreeMemorySize();
        if (total < 0 || free < 0 || free > total) {
            throw new IllegalStateException("RAM occupied is currently unavailable");
        }
        return total - free;
    }
}
