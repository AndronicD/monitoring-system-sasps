package sasps.bench;

import sasps.contracts.Metric;
import sasps.contracts.MetricCollector;
import sasps.contracts.Reading;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Benchmark-only collector. Adds N cheap synthetic gauges so high-frequency scenarios carry a
 * realistic payload, and a {@code bench.spike} pulse used to measure alert detection latency.
 * An injected spike appears in exactly one sample as its pulse id (1, 2, ...), and the next sample
 * always reports 0 so an edge-triggered alert can re-arm.
 */
public final class SyntheticCollector implements MetricCollector {
    public static final String SPIKE = "bench.spike";

    private final int syntheticMetrics;
    private final AtomicLong pendingInjectionNanos = new AtomicLong();
    private final Map<Long, Long> injectedAt = new ConcurrentHashMap<>();
    private final AtomicLong emitted = new AtomicLong();
    private boolean lastWasPulse;
    private long ticks;

    public SyntheticCollector(int syntheticMetrics) {
        if (syntheticMetrics < 0) {
            throw new IllegalArgumentException("Synthetic metric count must not be negative");
        }
        this.syntheticMetrics = syntheticMetrics;
    }

    /** Requests a pulse in the next eligible sample; an injection pending a pulse is coalesced. */
    public void injectSpike() {
        pendingInjectionNanos.compareAndSet(0, System.nanoTime());
    }

    @Override
    public List<Metric> metrics() {
        List<Metric> metrics = new ArrayList<>();
        metrics.add(new Metric(SPIKE, "id", "benchmark", "SyntheticCollector",
            "Injected spike pulse id for alert-latency measurement, 0 when no pulse"));
        for (int i = 0; i < syntheticMetrics; i++) {
            metrics.add(new Metric("bench.synthetic." + i, "value", "benchmark", "SyntheticCollector",
                "Synthetic gauge that only adds payload to each sample"));
        }
        return metrics;
    }

    @Override
    public Map<String, Reading> collect(long nowNanos) {
        Map<String, Reading> readings = new LinkedHashMap<>();
        double spike = 0;
        if (lastWasPulse) {
            lastWasPulse = false;
        } else {
            long injected = pendingInjectionNanos.getAndSet(0);
            if (injected != 0) {
                long id = emitted.incrementAndGet();
                injectedAt.put(id, injected);
                spike = id;
                lastWasPulse = true;
            }
        }
        readings.put(SPIKE, Reading.available(spike));
        ticks++;
        for (int i = 0; i < syntheticMetrics; i++) {
            readings.put("bench.synthetic." + i, Reading.available((ticks * (i + 1)) % 1000));
        }
        return readings;
    }

    /** Removes and returns the injection time of a pulse, or null if unknown. */
    public Long takeInjection(long pulseId) {
        return injectedAt.remove(pulseId);
    }

    /** Pulses emitted before nowNanos - ageNanos that no alert has claimed; removes them. */
    public long drainUnclaimedOlderThan(long nowNanos, long ageNanos) {
        long count = 0;
        for (Map.Entry<Long, Long> entry : injectedAt.entrySet()) {
            if (nowNanos - entry.getValue() > ageNanos && injectedAt.remove(entry.getKey()) != null) {
                count++;
            }
        }
        return count;
    }

    public void clearInjections() {
        injectedAt.clear();
    }

    public long emittedPulses() {
        return emitted.get();
    }
}
