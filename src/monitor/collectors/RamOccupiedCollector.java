package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.RamOccupiedReader;

import java.time.Instant;
import java.util.Objects;

public class RamOccupiedCollector implements Collector {
    private final RamOccupiedReader reader;

    public RamOccupiedCollector(RamOccupiedReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public String name() {
        return "ram.occupied";
    }

    @Override
    public MetricSample collect() throws Exception {
        double value = reader.readValue();
        return new MetricSample(name(), value, "Bytes", Instant.now());
    }
}
