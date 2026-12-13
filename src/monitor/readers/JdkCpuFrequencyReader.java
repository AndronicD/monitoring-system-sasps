package sasps.monitor.readers;

public class JdkCpuFrequencyReader implements CpuFrequencyReader {
    @Override
    public double readValue() {
        throw new UnsupportedOperationException("The JDK does not expose CPU frequency; use OSHI");
    }
}
