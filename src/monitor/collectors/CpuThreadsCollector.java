package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.CpuThreadsReader;

import java.time.Instant;
import java.util.Objects;

public class CpuThreadsCollector implements Collector {
    private final CpuThreadsReader reader;

    public CpuThreadsCollector(CpuThreadsReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public String name() {
        return "cpu.threads";
    }

    @Override
    public MetricSample collect() throws Exception {
        double value = reader.readValue();
        return new MetricSample(name(), value, "count", Instant.now());
    }
}
