package sasps.dashboard.mvc;

import sasps.contracts.Metric;
import sasps.contracts.Reading;
import sasps.contracts.Sample;
import sasps.monitoring.demo.SampleHistory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Model: dashboard state (thresholds) and rules (status per metric), independent of HTTP and JSON. */
public final class DashboardModel {
    public static final String ALL_SCOPES = "all";

    /** Startup rules; the heap limits assume the scripts' -Xmx64m cap. */
    private static final List<Threshold> DEFAULTS = List.of(
        new Threshold("host.cpu.percent", 70, 90, Direction.ABOVE),
        new Threshold("process.cpu.percent", 50, 80, Direction.ABOVE),
        new Threshold("jvm.heap.used.bytes", 48 * 1024 * 1024, 58 * 1024 * 1024, Direction.ABOVE),
        new Threshold("jvm.threads.live", 50, 100, Direction.ABOVE));

    /** Which side of a threshold is bad: high values (CPU, heap) or low values. */
    public enum Direction {
        ABOVE("above"),
        BELOW("below");

        private final String wireName;

        Direction(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Direction fromWireName(String name) {
            for (Direction direction : values()) {
                if (direction.wireName.equals(name)) {
                    return direction;
                }
            }
            throw new IllegalArgumentException("direction must be \"above\" or \"below\"");
        }
    }

    /** Declared from least to most severe for the overall status; NONE means "no rule". */
    public enum Status {
        NONE,
        OK,
        UNKNOWN,
        WARN,
        CRIT
    }

    /** A user display rule for one metric. Construction enforces the domain invariants. */
    public record Threshold(String metric, double warn, double crit, Direction direction) {
        public Threshold {
            if (!Double.isFinite(warn)) {
                throw new IllegalArgumentException("warn must be a finite number");
            }
            if (!Double.isFinite(crit)) {
                throw new IllegalArgumentException("crit must be a finite number");
            }
            if (direction == Direction.ABOVE && warn > crit) {
                throw new IllegalArgumentException("For direction above, warn must be <= crit");
            }
            if (direction == Direction.BELOW && warn < crit) {
                throw new IllegalArgumentException("For direction below, warn must be >= crit");
            }
        }
    }

    /** {@code sinceSequence} is the first sample of the current uninterrupted run of {@code status}. */
    public record MetricStatus(Metric metric, Reading reading, Threshold threshold, Status status,
                               long sinceSequence) {
    }

    public record Snapshot(long sequence, Instant timestamp, Status overall, Map<Status, Integer> counts,
                           List<MetricStatus> metrics) {
    }

    private final SampleHistory history;
    private final List<Metric> metrics;
    private final Set<String> metricIds;
    private final Set<String> scopes;
    // Copy-on-write: writes replace the immutable map, so each status read uses it without a lock or copy.
    private volatile Map<String, Threshold> thresholds;

    public DashboardModel(SampleHistory history, List<Metric> metrics) {
        this.history = history;
        this.metrics = List.copyOf(metrics);
        this.metricIds = metrics.stream().map(Metric::id).collect(Collectors.toUnmodifiableSet());
        Set<String> knownScopes = new HashSet<>(Set.of(ALL_SCOPES));
        for (Metric metric : metrics) {
            String scope = metric.scope();
            knownScopes.add(scope);
            for (int slash = scope.indexOf('/'); slash > 0; slash = scope.indexOf('/', slash + 1)) {
                knownScopes.add(scope.substring(0, slash));
            }
        }
        this.scopes = Set.copyOf(knownScopes);
        Map<String, Threshold> defaults = new HashMap<>();
        for (Threshold threshold : DEFAULTS) {
            if (metricIds.contains(threshold.metric())) {
                defaults.put(threshold.metric(), threshold);
            }
        }
        this.thresholds = Map.copyOf(defaults);
    }

    public static Status evaluate(Threshold threshold, Reading reading) {
        if (threshold == null) {
            return Status.NONE;
        }
        if (reading == null || reading.value() == null) {
            return Status.UNKNOWN;
        }
        double value = reading.value();
        boolean above = threshold.direction() == Direction.ABOVE;
        if (above ? value >= threshold.crit() : value <= threshold.crit()) {
            return Status.CRIT;
        }
        if (above ? value >= threshold.warn() : value <= threshold.warn()) {
            return Status.WARN;
        }
        return Status.OK;
    }

    public boolean isKnownScope(String scope) {
        return scopes.contains(scope);
    }

    public Optional<Snapshot> snapshot(String scope) {
        List<Sample> samples = history.snapshot();
        if (samples.isEmpty()) {
            return Optional.empty();
        }
        Sample latest = samples.get(samples.size() - 1);
        Map<String, Threshold> rules = thresholds;
        Map<Status, Integer> counts = new EnumMap<>(Status.class);
        for (Status status : Status.values()) {
            counts.put(status, 0);
        }
        Status overall = Status.NONE;
        List<MetricStatus> statuses = new ArrayList<>();
        for (Metric metric : metrics) {
            if (!scope.equals(ALL_SCOPES) && !inScope(metric, scope)) {
                continue;
            }
            Threshold rule = rules.get(metric.id());
            Reading reading = latest.readings().get(metric.id());
            Status status = evaluate(rule, reading);
            statuses.add(new MetricStatus(metric, reading, rule, status,
                sinceSequence(samples, metric.id(), rule, status)));
            counts.merge(status, 1, Integer::sum);
            if (status.compareTo(overall) > 0) {
                overall = status;
            }
        }
        return Optional.of(new Snapshot(latest.sequence(), latest.timestamp(), overall,
            Collections.unmodifiableMap(counts), List.copyOf(statuses)));
    }

    /** Thresholds in metadata order, so every response lists them deterministically. */
    public List<Threshold> thresholds() {
        Map<String, Threshold> rules = thresholds;
        return metrics.stream().map(m -> rules.get(m.id())).filter(t -> t != null).toList();
    }

    public void putThreshold(Threshold threshold) {
        if (!metricIds.contains(threshold.metric())) {
            throw new IllegalArgumentException("Unknown metric: " + threshold.metric());
        }
        synchronized (this) {
            Map<String, Threshold> next = new HashMap<>(thresholds);
            next.put(threshold.metric(), threshold);
            thresholds = Map.copyOf(next);
        }
    }

    public boolean removeThreshold(String metric) {
        synchronized (this) {
            if (!thresholds.containsKey(metric)) {
                return false;
            }
            Map<String, Threshold> next = new HashMap<>(thresholds);
            next.remove(metric);
            thresholds = Map.copyOf(next);
            return true;
        }
    }

    private static long sinceSequence(List<Sample> samples, String metric, Threshold rule, Status current) {
        for (int i = samples.size() - 1; i >= 0; i--) {
            if (evaluate(rule, samples.get(i).readings().get(metric)) != current) {
                return samples.get(i + 1).sequence();
            }
        }
        return samples.get(0).sequence();
    }

    private static boolean inScope(Metric metric, String scope) {
        return metric.scope().equals(scope) || metric.scope().startsWith(scope + "/");
    }
}
