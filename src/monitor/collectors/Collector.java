package sasps.monitor.collectors;

import sasps.monitor.metric.MetricSample;

public interface Collector {
    String name();

    MetricSample collect() throws Exception;
}
