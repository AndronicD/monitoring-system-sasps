package sasps.monitor.readers;

public class JdkCpuPhysicalCoreCountReader implements CpuPhysicalCoreCountReader {
    @Override
    public double readValue() {
        throw new UnsupportedOperationException("The JDK does not expose physical CPU core count; use OSHI");
    }
}
