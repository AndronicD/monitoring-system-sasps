package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.DiskSizeReader;

import java.time.Instant;
import java.util.Objects;

public class DiskSizeCollector implements Collector {
    private final DiskSizeReader reader;
    private final String name;

    public DiskSizeCollector(DiskSizeReader reader) {
        this(reader, "disk.size");
    }

    public DiskSizeCollector(DiskSizeReader reader, String name) {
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
