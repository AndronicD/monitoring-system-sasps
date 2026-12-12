package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.CpuUsageReader;

import java.time.Instant;

public class CpuUsageCollector implements Collector{
    private final CpuUsageReader reader;
    public CpuUsageCollector(CpuUsageReader reader) {
        this.reader = reader;
    }
    @Override
    public String name() {
        return "cpu.usage";
    }
    @Override
    public MetricSample collect() throws Exception{
        double load = reader.readPercent();
        return new MetricSample(
                name(),
                load,
        "percent",
                Instant.now()
        );
    }
}
