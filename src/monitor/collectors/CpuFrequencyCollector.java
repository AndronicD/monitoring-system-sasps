package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.CpuFrequencyReader;

import java.time.Instant;
import java.util.Objects;

public class CpuFrequencyCollector implements Collector {
    private final CpuFrequencyReader reader;

    public CpuFrequencyCollector(CpuFrequencyReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public String name() {
        return "cpu.frequency";
    }

    @Override
    public MetricSample collect() throws Exception {
        double value = reader.readValue();
        return new MetricSample(name(), value, "Hz", Instant.now());
    }
}
