package sasps.alerts;

import sasps.contracts.Reading;
import sasps.contracts.Sample;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static sasps.TestSuite.check;
import static sasps.TestSuite.expect;

public final class AlertTests {
    private AlertTests() {
    }

    public static void run() {
        AlertRule rule = AlertRule.parse("process.cpu.percent>80");
        check(rule.metricId().equals("process.cpu.percent") && rule.threshold() == 80, "Parse alert rule");
        check(AlertRule.parse(rule.toString()).equals(rule), "Alert rule round-trips through toString");
        expect(IllegalArgumentException.class, () -> AlertRule.parse("cpu<80"));
        expect(IllegalArgumentException.class, () -> AlertRule.parse(">80"));
        expect(IllegalArgumentException.class, () -> AlertRule.parse("cpu>x"));

        AlertMonitor monitor = new AlertMonitor(List.of(new AlertRule("m", 10)), 2);
        List<Alert> heard = new ArrayList<>();
        monitor.onAlert(heard::add);
        double[] values = {5, 11, 12, 10, 15, 20, 9, 30};
        for (int i = 0; i < values.length; i++) {
            monitor.accept(sample(i + 1, Reading.available(values[i])));
        }
        monitor.accept(sample(9, Reading.unavailable("gone")));
        monitor.accept(sample(10, Reading.available(40)));
        check(heard.stream().map(Alert::sampleSequence).toList().equals(List.of(2L, 5L, 8L)),
            "Alerts fire on crossing above, re-arm at or below threshold, ignore unavailable readings");
        check(monitor.total() == 3 && monitor.recent().size() == 2
            && monitor.recent().get(1).sampleSequence() == 8, "Recent alerts are bounded, newest last");
        expect(IllegalArgumentException.class, () -> new AlertMonitor(List.of(), 0));
    }

    private static Sample sample(long sequence, Reading reading) {
        return new Sample(sequence, Instant.EPOCH, 100, 0, Map.of("m", reading));
    }
}
