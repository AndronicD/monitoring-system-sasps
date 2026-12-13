package sasps.monitor.readers;

public interface CpuUsageReader {
    double readPercent() throws Exception;
}
