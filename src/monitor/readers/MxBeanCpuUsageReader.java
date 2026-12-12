package sasps.monitor.readers;

import java.lang.management.ManagementFactory;

public class MxBeanCpuUsageReader implements CpuUsageReader{
    private final com.sun.management.OperatingSystemMXBean bean;
    public MxBeanCpuUsageReader() {
        var bean = ManagementFactory.getOperatingSystemMXBean();
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean supportedBean))
            throw new IllegalStateException("CPU Usage is unavailable through this method");
        this.bean = supportedBean;
    }

    @Override
    public double readPercent() {
        double cpuLoad = bean.getCpuLoad();
        if (!Double.isFinite(cpuLoad) || cpuLoad < 0 || cpuLoad > 1) {
            throw new IllegalStateException(
                    "CPU usage is currently unavailable");
        }
        return cpuLoad* 100.0;
    }
}
