package sasps.bench;

import sasps.alerts.Alert;
import sasps.distribution.DeliveryStats;
import sasps.distribution.EventDistributor;
import sasps.stats.Stats;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * In-process side of the benchmark. Injects spikes on a fixed schedule, turns alerts on
 * {@code bench.spike} into detection latencies, and serves a plain-text key=value report for a
 * measurement window that starts at {@link #reset()}. CPU is also measured externally by the runner.
 */
public final class BenchProbe implements AutoCloseable {
    private final EventDistributor distributor;
    private final SyntheticCollector synthetic;
    private final long graceNanos;
    private final List<Double> alertLatenciesMs = new ArrayList<>();
    private final com.sun.management.ThreadMXBean threads =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final com.sun.management.OperatingSystemMXBean os =
        (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private ScheduledExecutorService injector;
    private long missedAlerts;
    private long startNanos;
    private long startCpuNanos;
    private long startAllocated;
    private long startGcCount;
    private long startGcMillis;

    public BenchProbe(EventDistributor distributor, SyntheticCollector synthetic, int intervalMs) {
        this.distributor = distributor;
        this.synthetic = synthetic;
        this.graceNanos = TimeUnit.MILLISECONDS.toNanos(2L * intervalMs + 250);
        reset();
    }

    public void startSpikes(long everyMs) {
        if (everyMs <= 0) {
            return;
        }
        injector = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "spike-injector");
            thread.setDaemon(true);
            return thread;
        });
        injector.scheduleAtFixedRate(synthetic::injectSpike, everyMs, everyMs, TimeUnit.MILLISECONDS);
    }

    public void onAlert(Alert alert) {
        if (!alert.rule().metricId().equals(SyntheticCollector.SPIKE)) {
            return;
        }
        Long injected = synthetic.takeInjection((long) alert.value());
        if (injected != null) {
            synchronized (this) {
                alertLatenciesMs.add((alert.detectedNanos() - injected) / 1_000_000.0);
            }
        }
    }

    public synchronized String reset() {
        distributor.stats().reset();
        synthetic.clearInjections();
        alertLatenciesMs.clear();
        missedAlerts = 0;
        startNanos = System.nanoTime();
        startCpuNanos = os.getProcessCpuTime();
        startAllocated = allocatedBytes();
        startGcCount = gcCount();
        startGcMillis = gcMillis();
        return "reset=ok\n";
    }

    public synchronized String report() {
        long now = System.nanoTime();
        missedAlerts += synthetic.drainUnclaimedOlderThan(now, graceNanos);
        double windowMs = (now - startNanos) / 1_000_000.0;
        double[] latencies = alertLatenciesMs.stream().mapToDouble(Double::doubleValue).toArray();
        DeliveryStats.Snapshot delivery = distributor.stats().snapshot();
        StringBuilder text = new StringBuilder();
        put(text, "variant", distributor.variant());
        put(text, "windowMs", windowMs);
        put(text, "processCpuPercentOfCore", 100.0 * (os.getProcessCpuTime() - startCpuNanos) / (now - startNanos));
        put(text, "samplesPublished", delivery.published());
        put(text, "deliveries", delivery.delivered());
        put(text, "samplesMissed", delivery.missed());
        put(text, "subscriberFailures", delivery.failures());
        put(text, "deliveryP50Us", delivery.p50Nanos() / 1000);
        put(text, "deliveryP95Us", delivery.p95Nanos() / 1000);
        put(text, "deliveryP99Us", delivery.p99Nanos() / 1000);
        put(text, "alertsDetected", latencies.length);
        put(text, "alertsMissed", missedAlerts);
        put(text, "alertP50Ms", Stats.percentile(latencies, 50));
        put(text, "alertP95Ms", Stats.percentile(latencies, 95));
        put(text, "alertP99Ms", Stats.percentile(latencies, 99));
        put(text, "allocatedMb", (allocatedBytes() - startAllocated) / 1048576.0);
        put(text, "gcCount", gcCount() - startGcCount);
        put(text, "gcTimeMs", gcMillis() - startGcMillis);
        put(text, "heapUsedMb", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576.0);
        put(text, "liveThreads", threads.getThreadCount());
        return text.toString();
    }

    private static void put(StringBuilder text, String key, Object value) {
        String rendered = value instanceof Double d ? String.format(Locale.ROOT, "%.4f", d) : String.valueOf(value);
        text.append(key).append('=').append(rendered).append('\n');
    }

    private static long gcCount() {
        long total = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionCount());
        }
        return total;
    }

    private static long gcMillis() {
        long total = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionTime());
        }
        return total;
    }

    @Override
    public void close() {
        if (injector != null) {
            injector.shutdownNow();
        }
    }

    /** Sum over live threads (JDK 17 has no process-wide total); bytes of threads that died are lost. */
    private long allocatedBytes() {
        long total = 0;
        for (long bytes : threads.getThreadAllocatedBytes(threads.getAllThreadIds())) {
            total += Math.max(0, bytes);
        }
        return total;
    }
}
