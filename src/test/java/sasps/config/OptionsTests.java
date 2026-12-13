package sasps.config;

import sasps.alerts.AlertRule;

import java.util.List;

import static sasps.TestSuite.check;
import static sasps.TestSuite.expect;

public final class OptionsTests {
    private OptionsTests() {
    }

    public static void run() {
        Options defaults = Options.parse();
        check(defaults.port() == 8080 && defaults.intervalMs() == 1000 && !defaults.benchmark(), "Defaults");
        check(defaults.variant("event-distribution").equals("observer"), "Pattern variant is the default");
        check(defaults.variant("dashboard").equals("mvc"), "MVC is the default dashboard");
        check(Options.parse("--variant", "dashboard=god").variant("dashboard").equals("god"),
            "God Controller dashboard selectable");
        check(defaults.alertRules().equals(List.of(new AlertRule("process.cpu.percent", 80))), "Default alert");

        Options bench = Options.parse("--benchmark", "--interval-ms", "1", "--variant",
            "event-distribution=polling", "--poll-interval-ms", "5", "--synthetic-metrics", "10",
            "--spike-every-ms", "4", "--extra-subscribers", "2", "--alert", "a>1", "--alert", "b>2");
        check(bench.benchmark() && bench.intervalMs() == 1 && bench.pollIntervalMs() == 5
            && bench.syntheticMetrics() == 10 && bench.spikeEveryMs() == 4 && bench.extraSubscribers() == 2,
            "Benchmark options parsed");
        check(bench.variant("event-distribution").equals("polling"), "Variant selection");
        check(bench.alertRules().size() == 2, "Repeatable alert rules replace the default");
        check(!bench.syntheticOnly() && Options.parse("--benchmark", "--collectors", "synthetic").syntheticOnly(),
            "Synthetic-only collectors in benchmark mode");
        expect(IllegalArgumentException.class, () -> Options.parse("--collectors", "synthetic"));
        expect(IllegalArgumentException.class, () -> Options.parse("--benchmark", "--collectors", "some"));

        expect(IllegalArgumentException.class, () -> Options.parse("--interval-ms", "99"));
        expect(IllegalArgumentException.class, () -> Options.parse("--benchmark", "--interval-ms", "0"));
        expect(IllegalArgumentException.class, () -> Options.parse("--spike-every-ms", "10"));
        expect(IllegalArgumentException.class, () -> Options.parse("--variant", "event-distribution=bogus"));
        expect(IllegalArgumentException.class, () -> Options.parse("--variant", "dashboard=observer"));
        expect(IllegalArgumentException.class, () -> Options.parse("--variant", "unknown=observer"));
        expect(IllegalArgumentException.class, () -> Options.parse("--port"));
        expect(IllegalArgumentException.class, () -> Options.parse("--nope", "1"));
        expect(IllegalArgumentException.class, () -> defaults.variant("unknown"));
    }
}
