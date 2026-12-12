package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.RamTotalReader;

import java.time.Instant;

public class RamTotalCollector implements Collector{
    private final RamTotalReader reader;
    public RamTotalCollector(RamTotalReader reader) {
        this.reader = reader;
    }
    @Override
    public String name() {
        return "ram.total";
    }
    @Override
    public MetricSample collect() throws Exception{
        double load = reader.readValue();
        return new MetricSample(
                name(),
                load,
                "Bytes",
                Instant.now()
        );
    }
}
