package sasps.monitor.tests;
import sasps.monitor.collectors.CpuUsageCollector;
import sasps.monitor.collectors.RamTotalCollector;
import sasps.monitor.metric.MetricSample;
import java.time.Instant;
public final class CollectorTests {
    private static int checks;
    private CollectorTests() {}
    public static void main(String[] args) throws Exception {
        cpuSampleContainsExpectedData();
        ramSampleContainsExpectedData();
        cpuInvokesReaderForEveryCollection();
        cpuPropagatesReaderFailure();
        ramPropagatesReaderFailure();
        metricSamplesHaveValueEquality();
        checks += NewCollectorTests.runTests();
        System.out.println("PASS: " + checks + " checks");
    }
    private static void cpuSampleContainsExpectedData() throws Exception {
        // Fake strategy: no hardware or OSHI required.
        var collector = new CpuUsageCollector(() -> 42.5);
        Instant before = Instant.now();
        MetricSample sample = collector.collect();
        Instant after = Instant.now();
        check(collector.name().equals("cpu.usage"), "CPU collector name");
        check(sample.name().equals("cpu.usage"), "CPU sample name");
        check(sample.value() == 42.5, "CPU value comes from reader");
        check(sample.unit().equals("percent"), "CPU unit");
        checkTimestamp(sample.timestamp(), before, after);
    }
    private static void ramSampleContainsExpectedData() throws Exception {
        double capacity = 16_000_000_000.0;
        var collector = new RamTotalCollector(() -> capacity);
        Instant before = Instant.now();
        MetricSample sample = collector.collect();
        Instant after = Instant.now();
        check(collector.name().equals("ram.total"), "RAM collector name");
        check(sample.name().equals("ram.total"), "RAM sample name");
        check(sample.value() == capacity, "RAM value comes from reader");
        // Matches your current implementation's capitalization.
        check(sample.unit().equals("Bytes"), "RAM unit");
        checkTimestamp(sample.timestamp(), before, after);
    }
    private static void cpuInvokesReaderForEveryCollection() throws Exception {
        int[] calls = {0};
        var collector = new CpuUsageCollector(() -> {
            calls[0]++;
            return calls[0] * 10.0;
        });
        MetricSample first = collector.collect();
        MetricSample second = collector.collect();
        check(calls[0] == 2, "Reader called once per collection");
        check(first.value() == 10.0, "First reading preserved");
        check(second.value() == 20.0, "Second reading is fresh");
    }
    private static void cpuPropagatesReaderFailure() {
        var failure = new IllegalStateException("CPU unavailable");
        var collector = new CpuUsageCollector(() -> {
            throw failure;
        });
        expectSameFailure(failure, () -> collector.collect());
    }
    private static void ramPropagatesReaderFailure() {
        var failure = new IllegalStateException("RAM unavailable");
        var collector = new RamTotalCollector(() -> {
            throw failure;
        });
        expectSameFailure(failure, () -> collector.collect());
    }
    private static void metricSamplesHaveValueEquality() {
        Instant timestamp = Instant.parse("2026-01-01T00:00:00Z");
        var first = new MetricSample(
                "cpu.usage", 25.0, "percent", timestamp
        );
        var second = new MetricSample(
                "cpu.usage", 25.0, "percent", timestamp
        );
        check(first.equals(second), "Equivalent samples are equal");
        check(first.hashCode() == second.hashCode(),
                "Equal samples have equal hash codes");
    }
    private static void checkTimestamp(
            Instant timestamp,
            Instant before,
            Instant after
    ) {
        check(timestamp != null, "Timestamp exists");
        check(!timestamp.isBefore(before), "Timestamp not before collection");
        check(!timestamp.isAfter(after), "Timestamp not after collection");
    }
    private static void expectSameFailure(
            Exception expected,
            CheckedAction action
    ) {
        try {
            action.run();
        } catch (Exception actual) {
            check(actual == expected, "Original reader failure propagated");
            return;
        }
        throw new AssertionError("Expected reader failure");
    }
    private static void check(boolean condition, String description) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAIL: " + description);
        }
    }
    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }
}
