package sasps.monitor.readers;

public class JdkCpuThreadsReader implements CpuThreadsReader {
    @Override
    public double readValue() {
        // This is the logical processor count available to the JVM, not Java thread count.
        return Runtime.getRuntime().availableProcessors();
    }
}
