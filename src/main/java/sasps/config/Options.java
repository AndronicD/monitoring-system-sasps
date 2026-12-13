package sasps.config;

import sasps.alerts.AlertRule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Command-line options shared by every component. Each team component registers its variants in
 * {@link #VARIANTS}; the first option listed is the pattern (default), the rest are anti-patterns.
 * Select one with {@code --variant component=option}.
 */
public record Options(int port, int intervalMs, String requestedInterface, String bindAddress,
                      boolean benchmark, Map<String, String> variants, long pollIntervalMs,
                      List<AlertRule> alertRules, int syntheticMetrics, long spikeEveryMs,
                      int extraSubscribers, boolean syntheticOnly) {

    public static final Map<String, List<String>> VARIANTS = Map.of(
        "event-distribution", List.of("observer", "polling"),
        "dashboard", List.of("mvc", "god")
    );

    public static final String USAGE = String.join("\n",
        "Options:",
        "  --port N                   0..65535, 0 picks a free port (default 8080)",
        "  --interval-ms N            sampling delay; 100..60000, or 1..60000 with --benchmark (default 1000)",
        "  --interface NAME           network interface or auto (default auto)",
        "  --bind ADDRESS             listen address (default 127.0.0.1)",
        "  --variant COMPONENT=NAME   component variant, see below",
        "  --poll-interval-ms N       polling variant: sleep between checks, 0 = busy spin (default 0)",
        "  --alert METRIC>THRESHOLD   alert rule, repeatable (default process.cpu.percent>80)",
        "  --benchmark                enable /bench endpoints, synthetic metrics and spikes",
        "  --synthetic-metrics N      benchmark only: extra synthetic gauges (default 0)",
        "  --spike-every-ms N         benchmark only: inject a bench.spike pulse every N ms, 0 = off",
        "  --extra-subscribers N      benchmark only: extra no-op sample subscribers (default 0)",
        "  --collectors all|synthetic benchmark only: synthetic = only the synthetic collector (default all)",
        "Variants: " + VARIANTS);

    public Options {
        variants = Map.copyOf(variants);
        alertRules = List.copyOf(alertRules);
    }

    public static Options parse(String... args) {
        int port = 8080;
        int intervalMs = 1000;
        String requestedInterface = "auto";
        String bindAddress = "127.0.0.1";
        boolean benchmark = false;
        Map<String, String> variants = new LinkedHashMap<>();
        VARIANTS.forEach((component, options) -> variants.put(component, options.get(0)));
        long pollIntervalMs = 0;
        List<AlertRule> alertRules = new ArrayList<>();
        int syntheticMetrics = 0;
        long spikeEveryMs = 0;
        int extraSubscribers = 0;
        boolean syntheticOnly = false;
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (option.equals("--benchmark")) {
                benchmark = true;
                continue;
            }
            if (i + 1 == args.length) {
                throw new IllegalArgumentException("Missing value for " + option + "\n" + USAGE);
            }
            String value = args[++i];
            switch (option) {
                case "--port" -> port = Integer.parseInt(value);
                case "--interval-ms" -> intervalMs = Integer.parseInt(value);
                case "--interface" -> requestedInterface = value;
                case "--bind" -> bindAddress = value;
                case "--variant" -> putVariant(variants, value);
                case "--poll-interval-ms" -> pollIntervalMs = Long.parseLong(value);
                case "--alert" -> alertRules.add(AlertRule.parse(value));
                case "--synthetic-metrics" -> syntheticMetrics = Integer.parseInt(value);
                case "--spike-every-ms" -> spikeEveryMs = Long.parseLong(value);
                case "--extra-subscribers" -> extraSubscribers = Integer.parseInt(value);
                case "--collectors" -> syntheticOnly = switch (value) {
                    case "all" -> false;
                    case "synthetic" -> true;
                    default -> throw new IllegalArgumentException("--collectors must be all or synthetic");
                };
                default -> throw new IllegalArgumentException("Unknown option: " + option + "\n" + USAGE);
            }
        }
        if (alertRules.isEmpty()) {
            alertRules.add(new AlertRule("process.cpu.percent", 80));
        }
        int minInterval = benchmark ? 1 : 100;
        if (port < 0 || port > 65535 || intervalMs < minInterval || intervalMs > 60_000) {
            throw new IllegalArgumentException("Port must be 0..65535; interval must be "
                + minInterval + "..60000 ms");
        }
        if (bindAddress.isBlank()) {
            throw new IllegalArgumentException("Bind address must not be blank");
        }
        if (pollIntervalMs < 0 || syntheticMetrics < 0 || spikeEveryMs < 0 || extraSubscribers < 0) {
            throw new IllegalArgumentException("Counts and intervals must not be negative");
        }
        if (!benchmark && (syntheticMetrics > 0 || spikeEveryMs > 0 || extraSubscribers > 0 || syntheticOnly)) {
            throw new IllegalArgumentException(
                "--synthetic-metrics, --spike-every-ms, --extra-subscribers and --collectors need --benchmark");
        }
        return new Options(port, intervalMs, requestedInterface, bindAddress, benchmark, variants,
            pollIntervalMs, alertRules, syntheticMetrics, spikeEveryMs, extraSubscribers, syntheticOnly);
    }

    private static void putVariant(Map<String, String> variants, String value) {
        int separator = value.indexOf('=');
        String component = separator < 0 ? value : value.substring(0, separator);
        String option = separator < 0 ? "" : value.substring(separator + 1);
        List<String> allowed = VARIANTS.get(component);
        if (allowed == null || !allowed.contains(option)) {
            throw new IllegalArgumentException("Unknown variant " + value + "; expected one of " + VARIANTS);
        }
        variants.put(component, option);
    }

    public String variant(String component) {
        String option = variants.get(component);
        if (option == null) {
            throw new IllegalArgumentException("Unregistered component: " + component);
        }
        return option;
    }
}
