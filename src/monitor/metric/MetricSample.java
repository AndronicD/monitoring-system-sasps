package sasps.monitor.metric;

import java.time.Instant;

public record MetricSample(
        String name,
        double value,
        String unit,
        Instant timestamp
) {}