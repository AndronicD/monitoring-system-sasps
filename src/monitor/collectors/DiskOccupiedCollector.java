package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.DiskOccupiedReader;

import java.time.Instant;
import java.util.Objects;

public class DiskOccupiedCollector implements Collector {
    private final DiskOccupiedReader reader;
    private final String name;

    public DiskOccupiedCollector(DiskOccupiedReader reader) {
        this(reader, "disk.occupied");
    }

    public DiskOccupiedCollector(DiskOccupiedReader reader, String name) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.name = Objects.requireNonNull(name, "name");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public MetricSample collect() throws Exception {
        double value = reader.readValue();
        return new MetricSample(name(), value, "Bytes", Instant.now());
    }
}
