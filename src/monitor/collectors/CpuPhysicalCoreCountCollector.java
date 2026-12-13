package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.CpuPhysicalCoreCountReader;

import java.time.Instant;
import java.util.Objects;

public class CpuPhysicalCoreCountCollector implements Collector {
    private final CpuPhysicalCoreCountReader reader;

    public CpuPhysicalCoreCountCollector(CpuPhysicalCoreCountReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public String name() {
        return "cpu.physical.cores";
    }

    @Override
    public MetricSample collect() throws Exception {
        double value = reader.readValue();
        return new MetricSample(name(), value, "count", Instant.now());
    }
}
