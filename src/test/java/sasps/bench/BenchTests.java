package sasps.bench;

import sasps.contracts.Reading;

import java.util.ArrayList;
import java.util.List;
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
        summary();
    }

    private static void summary() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (BenchmarkRunner.Variant variant : BenchmarkRunner.VARIANTS) {
            boolean pattern = variant == BenchmarkRunner.VARIANTS.get(0);
            for (int run = 1; run <= 10; run++) {
                rows.add(Map.of("scenario", "idle", "variant", variant.name(), "cpuSource", "ps",
                    "externalCpuPercentOfCore", Integer.toString((pattern ? 0 : 100) + run),
                    "liveThreads", Integer.toString((pattern ? 0 : 100) + run)));
            }
        }
        String md = BenchmarkRunner.summary(rows, BenchmarkRunner.SCENARIOS.subList(0, 1), "test",
            new BenchmarkRunner.Preset(10, 0, 30_000));
        String cpu = md.lines().filter(l -> l.startsWith("| **Process CPU")).findFirst().orElse("");
        String threads = md.lines().filter(l -> l.startsWith("| Live threads")).findFirst().orElse("");
        check(cpu.contains("(primary, Holm)") && cpu.endsWith("0.0000* | 0.0000* |"),
            "Primary metrics report Holm-adjusted p and mark significance");
        check(threads.endsWith("0.0000 | 0.0000 |"), "Exploratory metrics report raw p without a significance mark");
        check(md.contains("about 0.03% of a core"), "Summary states the ps CPU resolution for the window");
    }

    private static double spike(SyntheticCollector synthetic) {
        Map<String, Reading> readings = synthetic.collect(System.nanoTime());
        check(readings.size() == 4, "Every sample carries all synthetic gauges");
        return readings.get(SyntheticCollector.SPIKE).value();
    }
}
