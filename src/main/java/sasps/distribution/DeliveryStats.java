package sasps.distribution;

import sasps.stats.Stats;

import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

/** Thread-safe delivery counters plus a bounded reservoir of publish-to-subscriber latencies. */
public final class DeliveryStats {
    private static final int RESERVOIR = 1 << 17;

    private final LongAdder published = new LongAdder();
    private final LongAdder delivered = new LongAdder();
    private final LongAdder missed = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final long[] latencies = new long[RESERVOIR];
    private long recorded;

    void published() {
        published.increment();
    }

    void delivered(long latencyNanos) {
        delivered.increment();
        synchronized (latencies) {
            latencies[(int) (recorded++ % RESERVOIR)] = latencyNanos;
        }
    }

    void missed(long count) {
        missed.add(count);
    }

    void failed() {
        failures.increment();
    }

    public void reset() {
        published.reset();
        delivered.reset();
        missed.reset();
        failures.reset();
        synchronized (latencies) {
            recorded = 0;
        }
    }

    public Snapshot snapshot() {
        long[] copy;
        synchronized (latencies) {
            copy = Arrays.copyOf(latencies, (int) Math.min(recorded, RESERVOIR));
        }
        double[] values = Arrays.stream(copy).asDoubleStream().toArray();
        return new Snapshot(published.sum(), delivered.sum(), missed.sum(), failures.sum(),
            Stats.percentile(values, 50), Stats.percentile(values, 95), Stats.percentile(values, 99));
    }

    /** Latency percentiles are in nanoseconds and NaN when nothing was delivered. */
    public record Snapshot(long published, long delivered, long missed, long failures,
                           double p50Nanos, double p95Nanos, double p99Nanos) {
    }
}
