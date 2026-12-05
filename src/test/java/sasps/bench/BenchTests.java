package sasps.bench;

import sasps.contracts.Reading;

import java.util.Map;

import static sasps.TestSuite.check;
import static sasps.TestSuite.expect;

public final class BenchTests {
    private BenchTests() {
    }

    public static void run() {
        SyntheticCollector synthetic = new SyntheticCollector(3);
        check(synthetic.metrics().size() == 4, "Spike gauge plus synthetic gauges");
        check(spike(synthetic) == 0, "No pulse without injection");
        synthetic.injectSpike();
        synthetic.injectSpike();
        check(spike(synthetic) == 1, "Injection emits a pulse id; concurrent injections coalesce");
        synthetic.injectSpike();
        check(spike(synthetic) == 0, "A pulse is followed by a zero sample so alerts can re-arm");
        check(spike(synthetic) == 2, "Deferred injection is emitted next");
        check(synthetic.emittedPulses() == 2, "Emitted pulses counted");
        check(synthetic.takeInjection(1) != null && synthetic.takeInjection(1) == null, "Injection claimed once");
        check(synthetic.drainUnclaimedOlderThan(System.nanoTime() + 1_000_000_000L, 0) == 1,
            "Unclaimed pulses count as missed alerts");
        expect(IllegalArgumentException.class, () -> new SyntheticCollector(-1));

        check(BenchmarkRunner.parseCpuTime("0:01.50") == 1_500_000_000L, "ps cputime mm:ss.ss");
        check(BenchmarkRunner.parseCpuTime("1:02:03") == 3_723_000_000_000L, "ps cputime hh:mm:ss");
        check(BenchmarkRunner.parseCpuTime("1-00:00:00") == 86_400_000_000_000L, "ps cputime with days");
    }

    private static double spike(SyntheticCollector synthetic) {
        Map<String, Reading> readings = synthetic.collect(System.nanoTime());
        check(readings.size() == 4, "Every sample carries all synthetic gauges");
        return readings.get(SyntheticCollector.SPIKE).value();
    }
}
