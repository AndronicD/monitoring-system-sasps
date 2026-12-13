package sasps.monitor.tests;

import sasps.monitor.collectors.Collector;
import sasps.monitor.collectors.CpuFrequencyCollector;
import sasps.monitor.collectors.CpuPhysicalCoreCountCollector;
import sasps.monitor.collectors.CpuThreadsCollector;
import sasps.monitor.collectors.DiskOccupiedCollector;
import sasps.monitor.collectors.DiskSizeCollector;
import sasps.monitor.collectors.RamOccupiedCollector;
import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.JdkCpuFrequencyReader;
import sasps.monitor.readers.JdkCpuPhysicalCoreCountReader;

import java.time.Instant;

public final class NewCollectorTests {
    private static int checks;

    private NewCollectorTests() {}

    public static void main(String[] args) throws Exception {
        System.out.println("PASS: " + runTests() + " checks");
    }

    public static int runTests() throws Exception {
        checks = 0;
        testCollector(reader -> new CpuPhysicalCoreCountCollector(reader::readValue),
                "cpu.physical.cores", 8.0, "count",
                () -> new CpuPhysicalCoreCountCollector(null));
        testCollector(reader -> new CpuThreadsCollector(reader::readValue),
                "cpu.threads", 16.0, "count",
                () -> new CpuThreadsCollector(null));
        testCollector(reader -> new CpuFrequencyCollector(reader::readValue),
                "cpu.frequency", 2_400_000_000.0, "Hz",
                () -> new CpuFrequencyCollector(null));
        testCollector(reader -> new RamOccupiedCollector(reader::readValue),
                "ram.occupied", 6_000_000_000.0, "Bytes",
                () -> new RamOccupiedCollector(null));
        testCollector(reader -> new DiskSizeCollector(reader::readValue),
                "disk.size", 500_000_000_000.0, "Bytes",
                () -> new DiskSizeCollector(null));
        testCollector(reader -> new DiskOccupiedCollector(reader::readValue),
                "disk.occupied", 125_000_000_000.0, "Bytes",
                () -> new DiskOccupiedCollector(null));
        diskCustomNamesAndNullArguments();
        expectException(UnsupportedOperationException.class,
                () -> new JdkCpuPhysicalCoreCountReader().readValue(),
                "JDK physical core count is unsupported");
        expectException(UnsupportedOperationException.class,
                () -> new JdkCpuFrequencyReader().readValue(),
                "JDK CPU frequency is unsupported");
        return checks;
    }

    private static void testCollector(
            CollectorFactory factory, String name, double value, String unit,
            CheckedAction nullReaderConstructor
    ) throws Exception {
        checkSample(factory.create(() -> value), name, value, unit);

        int[] calls = {0};
        Collector collector = factory.create(() -> ++calls[0] * 10.0);
        check(calls[0] == 0, name + " does not read during construction");
        MetricSample first = collector.collect();
        MetricSample second = collector.collect();
        check(calls[0] == 2, name + " reader called once per collection");
        check(first.value() == 10.0, name + " first reading preserved");
        check(second.value() == 20.0, name + " second reading is fresh");

        // A checked exception must escape unchanged, not wrapped or replaced.
        Exception failure = new Exception(name + " unavailable");
        Collector failingCollector = factory.create(() -> { throw failure; });
        try {
            failingCollector.collect();
            throw new AssertionError("Expected reader failure: " + name);
        } catch (Exception actual) {
            check(actual == failure, name + " original checked failure propagated");
        }
        expectException(NullPointerException.class, nullReaderConstructor,
                name + " rejects null reader");
    }

    private static void diskCustomNamesAndNullArguments() throws Exception {
        checkSample(new DiskSizeCollector(() -> 750_000_000_000.0, "disk.data.size"),
                "disk.data.size", 750_000_000_000.0, "Bytes");
        checkSample(new DiskOccupiedCollector(() -> 250_000_000_000.0, "disk.data.occupied"),
                "disk.data.occupied", 250_000_000_000.0, "Bytes");
        expectException(NullPointerException.class,
                () -> new DiskSizeCollector(null, "disk.data.size"),
                "Custom disk size rejects null reader");
        expectException(NullPointerException.class,
                () -> new DiskOccupiedCollector(null, "disk.data.occupied"),
                "Custom disk occupied rejects null reader");
        expectException(NullPointerException.class,
                () -> new DiskSizeCollector(() -> 1.0, null),
                "Disk size rejects null name");
        expectException(NullPointerException.class,
                () -> new DiskOccupiedCollector(() -> 1.0, null),
                "Disk occupied rejects null name");
    }

    private static void checkSample(
            Collector collector, String name, double value, String unit
    ) throws Exception {
        Instant before = Instant.now();
        MetricSample sample = collector.collect();
        Instant after = Instant.now();
        check(collector.name().equals(name), name + " collector name");
        check(sample.name().equals(name), name + " sample name");
        check(sample.value() == value, name + " value comes from reader");
        check(sample.unit().equals(unit), name + " unit");
        check(sample.timestamp() != null, name + " timestamp exists");
        check(!sample.timestamp().isBefore(before), name + " timestamp not before collection");
        check(!sample.timestamp().isAfter(after), name + " timestamp not after collection");
    }

    private static void expectException(
            Class<? extends Exception> expected, CheckedAction action, String description
    ) {
        try {
            action.run();
        } catch (Exception actual) {
            check(expected.isInstance(actual), description);
            return;
        }
        throw new AssertionError("Expected " + expected.getSimpleName() + ": " + description);
    }

    private static void check(boolean condition, String description) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAIL: " + description);
        }
    }

    @FunctionalInterface
    private interface FakeReader {
        double readValue() throws Exception;
    }

    @FunctionalInterface
    private interface CollectorFactory {
        Collector create(FakeReader reader);
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }
}
