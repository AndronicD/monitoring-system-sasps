package sasps.distribution;

import sasps.contracts.Sample;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Anti-pattern: Busy Polling. The publisher only overwrites a shared "latest" slot; every
 * subscriber owns a thread that loops checking whether the slot changed. With a zero poll
 * interval the loop spins, burning a core per subscriber even when nothing happens; with a
 * positive interval it sleeps between checks, trading CPU for latency. Either way a subscriber
 * slower than the publisher silently skips samples, which is counted as missed.
 */
public final class BusyPollingDistributor implements EventDistributor {
    private final long pollIntervalNanos;
    private final DeliveryStats stats = new DeliveryStats();
    private final List<Thread> pollers = new CopyOnWriteArrayList<>();
    private volatile Envelope latest = new Envelope(0, null, 0);
    private volatile boolean running = true;

    public BusyPollingDistributor(long pollIntervalMs) {
        if (pollIntervalMs < 0) {
            throw new IllegalArgumentException("Poll interval must not be negative");
        }
        this.pollIntervalNanos = TimeUnit.MILLISECONDS.toNanos(pollIntervalMs);
    }

    @Override
    public String variant() {
        return "polling";
    }

    @Override
    public synchronized void subscribe(String name, Consumer<Sample> subscriber) {
        if (!running) {
            throw new IllegalStateException("Distributor is closed");
        }
        long startAfter = latest.sequence();
        Thread poller = new Thread(() -> poll(name, subscriber, startAfter), "poller-" + name);
        poller.setDaemon(true);
        pollers.add(poller);
        poller.start();
    }

    private void poll(String name, Consumer<Sample> subscriber, long startAfter) {
        long seen = startAfter;
        while (running) {
            Envelope current = latest;
            if (current.sequence() == seen) {
                if (pollIntervalNanos == 0) {
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(pollIntervalNanos);
                }
                continue;
            }
            if (current.sequence() > seen + 1) {
                stats.missed(current.sequence() - seen - 1);
            }
            seen = current.sequence();
            stats.delivered(System.nanoTime() - current.publishedNanos());
            try {
                subscriber.accept(current.sample());
            } catch (RuntimeException e) {
                stats.failed();
                System.err.println("SUBSCRIBER_FAILED " + name + ": " + e);
            }
        }
    }

    @Override
    public synchronized void publish(Sample sample) {
        stats.published();
        latest = new Envelope(latest.sequence() + 1, sample, System.nanoTime());
    }

    @Override
    public DeliveryStats stats() {
        return stats;
    }

    @Override
    public void close() {
        running = false;
        for (Thread poller : pollers) {
            LockSupport.unpark(poller);
            try {
                poller.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private record Envelope(long sequence, Sample sample, long publishedNanos) {
    }
}
