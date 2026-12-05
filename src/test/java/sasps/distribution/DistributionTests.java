package sasps.distribution;


import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static sasps.TestSuite.check;
import static sasps.TestSuite.expect;
import static sasps.TestSuite.sample;

public final class DistributionTests {
    private DistributionTests() {
    }

    public static void run() throws Exception {
        observerDeliversSynchronouslyAndIsolatesFailures();
        pollingDeliversLatest();
        pollingDropsSamplesForSlowSubscriber();
        pollingCloseStopsThreads();
        factory();
    }

    private static void observerDeliversSynchronouslyAndIsolatesFailures() {
        try (ObserverDistributor observer = new ObserverDistributor()) {
            List<Long> seen = new CopyOnWriteArrayList<>();
            observer.subscribe("broken", s -> {
                throw new IllegalStateException("intentional test failure");
            });
            observer.subscribe("ok", s -> seen.add(s.sequence()));
            for (long i = 1; i <= 3; i++) {
                observer.publish(sample(i));
            }
            check(seen.equals(List.of(1L, 2L, 3L)), "Observer delivers every sample in order, synchronously");
            DeliveryStats.Snapshot stats = observer.stats().snapshot();
            check(stats.published() == 3 && stats.delivered() == 6 && stats.failures() == 3
                && stats.missed() == 0, "Observer isolates a failing subscriber and counts failures");
            observer.stats().reset();
            check(observer.stats().snapshot().published() == 0, "Stats reset");
        }
    }

    private static void pollingDeliversLatest() throws Exception {
        try (BusyPollingDistributor polling = new BusyPollingDistributor(0)) {
            CountDownLatch got = new CountDownLatch(1);
            polling.subscribe("probe", s -> {
                if (s.sequence() == 7) {
                    got.countDown();
                }
            });
            polling.publish(sample(7));
            check(got.await(2, TimeUnit.SECONDS), "Polling subscriber eventually sees the published sample");
            check(polling.stats().snapshot().delivered() == 1, "Polling counts the delivery");
        }
    }

    private static void pollingDropsSamplesForSlowSubscriber() throws Exception {
        try (BusyPollingDistributor polling = new BusyPollingDistributor(1)) {
            CountDownLatch release = new CountDownLatch(1);
            List<Long> seen = new CopyOnWriteArrayList<>();
            polling.subscribe("slow", s -> {
                seen.add(s.sequence());
                awaitQuietly(release);
            });
            polling.publish(sample(1));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (seen.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            for (long i = 2; i <= 5; i++) {
                polling.publish(sample(i));
            }
            release.countDown();
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!seen.contains(5L) && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            DeliveryStats.Snapshot stats = polling.stats().snapshot();
            check(seen.equals(List.of(1L, 5L)), "Polling overwrites the slot, a slow subscriber skips samples");
            check(stats.missed() == 3 && stats.delivered() == 2 && stats.published() == 5,
                "Skipped samples are counted as missed");
        }
    }

    private static void pollingCloseStopsThreads() throws Exception {
        BusyPollingDistributor polling = new BusyPollingDistributor(0);
        polling.subscribe("closing-test", s -> { });
        check(pollerAlive(), "Each polling subscriber owns a thread");
        polling.close();
        check(!pollerAlive(), "Close stops poller threads");
        expect(IllegalStateException.class, () -> polling.subscribe("late", s -> { }));
        expect(IllegalArgumentException.class, () -> new BusyPollingDistributor(-1));
    }

    private static void factory() {
        try (EventDistributor observer = EventDistributors.create("observer", 0);
             EventDistributor polling = EventDistributors.create("polling", 5)) {
            check(observer.variant().equals("observer") && polling.variant().equals("polling"), "Factory variants");
        }
        expect(IllegalArgumentException.class, () -> EventDistributors.create("bogus", 0));
    }

    private static boolean pollerAlive() {
        return Thread.getAllStackTraces().keySet().stream()
            .anyMatch(t -> t.getName().equals("poller-closing-test") && t.isAlive());
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
