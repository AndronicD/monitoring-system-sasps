package sasps.monitor.readers;

import java.lang.management.ManagementFactory;

public class JdkRamTotalReader implements RamTotalReader {
    private final com.sun.management.OperatingSystemMXBean bean;
        public JdkRamTotalReader() {
            var bean = ManagementFactory.getOperatingSystemMXBean();
            if (!(bean instanceof com.sun.management.OperatingSystemMXBean supportedBean))
                throw new IllegalStateException("CPU Usage is unavailable through this method");
            this.bean = supportedBean;
        }
        @Override
        public double readValue() {
            double val =  bean.getTotalMemorySize();
            return val;
        }
    }
