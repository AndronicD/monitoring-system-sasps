package sasps.monitor.services;
import sasps.monitor.collectors.Collector;
import sasps.monitor.metric.MetricSample;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
public final class CollectorService implements AutoCloseable {
    private volatile List<MetricSample> latestSamples = List.of();
    private Instant latestSamplesTime;
    private final List<Collector> collectors;
    private final long periodMs;
    private final List<Consumer<List<MetricSample>>> listeners =
            new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor();
    private boolean started;
    private boolean closed;
    // Default: one second between collection cycles.
    public CollectorService(List<Collector> collectors) {
        this(collectors, 1_000);
    }
    public CollectorService(List<Collector> collectors, long periodMs) {
        if (periodMs <= 0) {
            throw new IllegalArgumentException(
                    "Collection period must be positive");
        }
        this.collectors = List.copyOf(collectors);
        this.periodMs = periodMs;
    }
    public List<MetricSample> getLatestSamples() {
        return latestSamples;
    }
    public Instant getLatestSamplesTime() {
        return latestSamplesTime;
    }
    public void addListener(Consumer<List<MetricSample>> listener) {
        listeners.add(Objects.requireNonNull(listener));
    }
    public void removeListener(Consumer<List<MetricSample>> listener) {
        listeners.remove(listener);
    }
    public synchronized void start() {
        if (closed) {
            throw new IllegalStateException("Service is closed");
        }
        if (started) {
            return;
        }
        started = true;
        scheduler.scheduleWithFixedDelay(
                this::collectAndPublish,
                periodMs,
                periodMs,
                TimeUnit.MILLISECONDS
        );
    }
    private void collectAndPublish() {
        List<MetricSample> samples = new ArrayList<>();
        for (Collector collector : collectors) {
            try {
                samples.add(Objects.requireNonNull(
                        collector.collect(),
                        "Collector returned a null sample"
                ));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                // One failed collector does not stop the others.
                System.err.println(
                        "Collection failed for "
                                + collector.getClass().getSimpleName()
                );
                e.printStackTrace(System.err);
            }
        }
        // Listeners cannot modify the published batch.
        List<MetricSample> batch = List.copyOf(samples);
        latestSamples = batch;
        latestSamplesTime = Instant.now();
        for (Consumer<List<MetricSample>> listener : listeners) {
            try {
                listener.accept(batch);
            } catch (RuntimeException e) {
                // One failed listener does not stop the others
                // or cancel future scheduled collection cycles.
                System.err.println("Collector listener failed");
                e.printStackTrace(System.err);
            }
        }
    }
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        scheduler.shutdownNow();
    }
}