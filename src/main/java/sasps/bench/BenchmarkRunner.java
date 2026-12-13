package sasps.bench;

import sasps.stats.Stats;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs every (scenario, variant) pair in a fresh child JVM with identical flags, interleaving variants
 * round-robin so drift (thermal, background load) hits all variants equally. Writes raw CSV and a
 * Markdown summary with median [IQR] and Mann-Whitney U tests of the pattern against each alternative.
 */
public final class BenchmarkRunner {
    private static final Pattern LISTENING = Pattern.compile("^LISTENING http://[^:]+:(\\d+)");
    private static final List<String> JVM_FLAGS = List.of("-Xms32m", "-Xmx64m");
    private static final double ALPHA = 0.05;

    record Scenario(String name, String description, List<String> args) {
    }

    record Variant(String name, List<String> args) {
    }

    record Preset(int runs, long warmupMs, long windowMs) {
    }

    /**
     * Pre-registered primary metrics (the M1 hypothesis): their p-values are Holm-corrected as one
     * family across scenarios and contrasts. Every other metric is exploratory and reported uncorrected.
     */
    static final List<String> PRIMARY = List.of("externalCpuPercentOfCore", "alertP99Ms");

    /** Metrics compared in the summary: report key, label. */
    private static final List<String[]> METRICS = List.of(
        new String[] {"externalCpuPercentOfCore", "Process CPU (% of one core, OS-measured)"},
        new String[] {"alertP99Ms", "Alert latency p99 (ms)"},
        new String[] {"samplesPerSecond", "Achieved sample rate (samples/s)"},
        new String[] {"alertP50Ms", "Alert latency p50 (ms)"},
        new String[] {"alertsMissed", "Alerts missed"},
        new String[] {"samplesMissed", "Samples missed by subscribers"},
        new String[] {"deliveryP99Us", "Delivery latency p99 (us)"},
        new String[] {"allocatedMb", "Allocated (MB)"},
        new String[] {"gcCount", "GC collections"},
        new String[] {"heapUsedMb", "Heap used at end (MB)"},
        new String[] {"liveThreads", "Live threads"});

    static final List<Scenario> SCENARIOS = List.of(
        new Scenario("idle", "1000 ms sampling, no spikes, no synthetic load",
            List.of("--interval-ms", "1000", "--spike-every-ms", "0")),
        new Scenario("nominal", "100 ms sampling, spike every 300 ms",
            List.of("--interval-ms", "100", "--spike-every-ms", "300")),
        new Scenario("high-frequency", "5 ms sampling, synthetic collector only (100 metrics), spike every 20 ms",
            List.of("--interval-ms", "5", "--collectors", "synthetic", "--synthetic-metrics", "100",
                "--spike-every-ms", "20")),
        new Scenario("burst", "1 ms sampling, synthetic collector only (200 metrics), 4 extra subscribers, "
            + "spike every 4 ms", List.of("--interval-ms", "1", "--collectors", "synthetic",
                "--synthetic-metrics", "200", "--extra-subscribers", "4", "--spike-every-ms", "4")));

    static final List<Variant> VARIANTS = List.of(
        new Variant("observer", List.of("--variant", "event-distribution=observer")),
        new Variant("polling-spin", List.of("--variant", "event-distribution=polling",
            "--poll-interval-ms", "0")),
        new Variant("polling-sleep-5ms", List.of("--variant", "event-distribution=polling",
            "--poll-interval-ms", "5")));

    private static final Map<String, Preset> PRESETS = Map.of(
        "quick", new Preset(3, 2_000, 5_000),
        "full", new Preset(10, 10_000, 30_000));

    private BenchmarkRunner() {
    }

    public static void main(String[] args) throws Exception {
        String presetName = "quick";
        Path out = Path.of("build", "bench");
        List<String> onlyScenarios = new ArrayList<>();
        Integer runsOverride = null;
        Path fromCsv = null;
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length) {
                throw new IllegalArgumentException(
                    "Expected --preset quick|full --out DIR --scenario NAME --runs N --from-csv FILE");
            }
            switch (args[i]) {
                case "--preset" -> presetName = args[i + 1];
                case "--out" -> out = Path.of(args[i + 1]);
                case "--scenario" -> onlyScenarios.add(args[i + 1]);
                case "--runs" -> runsOverride = Integer.parseInt(args[i + 1]);
                case "--from-csv" -> fromCsv = Path.of(args[i + 1]);
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        Preset preset = PRESETS.get(presetName);
        if (preset == null) {
            throw new IllegalArgumentException("Unknown preset " + presetName + "; expected " + PRESETS.keySet());
        }
        if (runsOverride != null) {
            preset = new Preset(runsOverride, preset.warmupMs(), preset.windowMs());
        }
        List<Scenario> scenarios = SCENARIOS.stream()
            .filter(s -> onlyScenarios.isEmpty() || onlyScenarios.contains(s.name())).toList();
        if (scenarios.isEmpty()) {
            throw new IllegalArgumentException("No scenario matches " + onlyScenarios);
        }
        Files.createDirectories(out.resolve("logs"));
        if (fromCsv != null) {
            List<Map<String, String>> rows = readCsv(fromCsv);
            Path summary = out.resolve("summary-" + presetName + ".md");
            Files.writeString(summary, summary(rows, scenarios, presetName, preset), StandardCharsets.UTF_8);
            System.out.println("Re-rendered " + fromCsv + " (" + rows.size() + " runs) into " + summary);
            return;
        }

        List<Map<String, String>> results = new ArrayList<>();
        int total = scenarios.size() * preset.runs() * VARIANTS.size();
        int done = 0;
        for (Scenario scenario : scenarios) {
            for (int run = 1; run <= preset.runs(); run++) {
                for (Variant variant : VARIANTS) {
                    done++;
                    System.out.printf(Locale.ROOT, "[%d/%d] %s %s run %d%n", done, total, scenario.name(),
                        variant.name(), run);
                    Map<String, String> row = runOnce(scenario, variant, run, preset, out.resolve("logs"));
                    results.add(row);
                    System.out.printf(Locale.ROOT, "    cpu=%s%% alertP99=%sms missed=%s%n",
                        row.get("externalCpuPercentOfCore"), row.get("alertP99Ms"), row.get("alertsMissed"));
                }
            }
        }
        Path csv = out.resolve("results-" + presetName + ".csv");
        Files.writeString(csv, csv(results), StandardCharsets.UTF_8);
        Path summary = out.resolve("summary-" + presetName + ".md");
        Files.writeString(summary, summary(results, scenarios, presetName, preset), StandardCharsets.UTF_8);
        System.out.println("Wrote " + csv + " and " + summary);
    }

    private static Map<String, String> runOnce(Scenario scenario, Variant variant, int run, Preset preset,
                                               Path logs) throws Exception {
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> command = new ArrayList<>(List.of(java));
        command.addAll(JVM_FLAGS);
        command.addAll(List.of("--add-modules", "jdk.httpserver", "-cp", System.getProperty("java.class.path"),
            "sasps.Main", "--port", "0", "--benchmark"));
        command.addAll(scenario.args());
        command.addAll(variant.args());
        Path log = logs.resolve(scenario.name() + "-" + variant.name() + "-" + run + ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true)
            .redirectOutput(log.toFile()).start();
        try {
            int port = awaitPort(process, log);
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            String base = "http://127.0.0.1:" + port;
            Thread.sleep(preset.warmupMs());
            get(client, base + "/bench/reset");
            long cpuStart = cpuNanos(process);
            long wallStart = System.nanoTime();
            Thread.sleep(preset.windowMs());
            long cpuEnd = cpuNanos(process);
            long wallEnd = System.nanoTime();
            Properties report = new Properties();
            report.load(new StringReader(get(client, base + "/bench/report")));
            Map<String, String> row = new LinkedHashMap<>();
            row.put("scenario", scenario.name());
            row.put("variant", variant.name());
            row.put("run", Integer.toString(run));
            row.put("externalCpuPercentOfCore", cpuStart < 0 || cpuEnd < 0 ? "NaN"
                : format(100.0 * (cpuEnd - cpuStart) / (wallEnd - wallStart)));
            row.put("cpuSource", process.toHandle().info().totalCpuDuration().isPresent() ? "ProcessHandle" : "ps");
            row.put("samplesPerSecond", format(1000.0 * parse(report.getProperty("samplesPublished"))
                / parse(report.getProperty("windowMs"))));
            for (String key : report.stringPropertyNames().stream().sorted().toList()) {
                if (!key.equals("variant")) {
                    row.put(key, report.getProperty(key));
                }
            }
            return row;
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
        }
    }

    private static int awaitPort(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("Child exited early; see " + log + "\n" + Files.readString(log));
            }
            for (String line : Files.readAllLines(log)) {
                Matcher matcher = LISTENING.matcher(line);
                if (matcher.find()) {
                    return Integer.parseInt(matcher.group(1));
                }
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("Child did not report LISTENING; see " + log);
    }

    /** OS-reported CPU time of the child; falls back to {@code ps} where ProcessHandle lacks it (macOS). */
    static long cpuNanos(Process process) throws IOException, InterruptedException {
        var direct = process.toHandle().info().totalCpuDuration();
        if (direct.isPresent()) {
            return direct.get().toNanos();
        }
        Process ps = new ProcessBuilder("ps", "-o", "time=", "-p", Long.toString(process.pid()))
            .redirectErrorStream(true).start();
        String out = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        return ps.waitFor() == 0 && !out.isEmpty() ? parseCpuTime(out) : -1L;
    }

    /** Parses ps cputime: {@code [[dd-]hh:]mm:ss[.ss]}. */
    static long parseCpuTime(String text) {
        String rest = text.trim();
        long days = 0;
        int dash = rest.indexOf('-');
        if (dash >= 0) {
            days = Long.parseLong(rest.substring(0, dash));
            rest = rest.substring(dash + 1);
        }
        String[] parts = rest.split(":");
        double seconds = Double.parseDouble(parts[parts.length - 1]);
        long minutes = parts.length >= 2 ? Long.parseLong(parts[parts.length - 2]) : 0;
        long hours = parts.length >= 3 ? Long.parseLong(parts[parts.length - 3]) : 0;
        return Math.round(((days * 24 + hours) * 3600 + minutes * 60 + seconds) * 1e9);
    }

    private static String get(HttpClient client, String url) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(url + " returned " + response.statusCode());
        }
        return response.body();
    }

    private static String csv(List<Map<String, String>> rows) {
        List<String> columns = new ArrayList<>(rows.get(0).keySet());
        StringBuilder text = new StringBuilder(String.join(",", columns)).append('\n');
        for (Map<String, String> row : rows) {
            text.append(String.join(",", columns.stream().map(c -> row.getOrDefault(c, "")).toList()))
                .append('\n');
        }
        return text.toString();
    }

    static List<Map<String, String>> readCsv(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String[] columns = lines.get(0).split(",", -1);
        List<Map<String, String>> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] cells = line.split(",", -1);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < columns.length; i++) {
                row.put(columns[i], i < cells.length ? cells[i] : "");
            }
            rows.add(row);
        }
        return rows;
    }

    static String summary(List<Map<String, String>> rows, List<Scenario> scenarios, String presetName,
                          Preset preset) {
        StringBuilder md = new StringBuilder();
        md.append("# Event distribution benchmark (").append(presetName).append(")\n\n");
        md.append("Generated ").append(Instant.now()).append(" on ").append(System.getProperty("os.name"))
            .append(' ').append(System.getProperty("os.arch")).append(", ")
            .append(Runtime.getRuntime().availableProcessors()).append(" logical CPUs, Java ")
            .append(System.getProperty("java.version")).append(".\n\n");
        md.append(String.format(Locale.ROOT,
            "Each cell is the median [IQR] over %d runs; every run is a fresh JVM (%s), %d ms warm-up, "
                + "%d ms measurement window. Variants run round-robin. p-values: two-sided Mann-Whitney U, "
                + "observer vs the column variant, alpha = %.2f. **Primary** metrics (%s) are the "
                + "pre-registered hypothesis tests: their p-values are Holm-adjusted as one family across "
                + "all scenarios and contrasts, and `*` marks significance after correction. Other metrics "
                + "are exploratory: raw p-values, no correction, no `*`.%s\n\n",
            preset.runs(), String.join(" ", JVM_FLAGS), preset.warmupMs(), preset.windowMs(), ALPHA,
            String.join(", ", METRICS.stream().filter(m -> PRIMARY.contains(m[0])).map(m -> m[1]).toList()),
            preset.runs() < 4 ? " With fewer than 4 runs per variant the exact test cannot reach p < 0.05, "
                + "so this is a preliminary sanity check, not the final evaluation." : ""));
        if (rows.stream().anyMatch(r -> "ps".equals(r.get("cpuSource")))) {
            md.append(String.format(Locale.ROOT,
                "CPU was read with `ps` (ProcessHandle had no CPU time for the child). macOS `ps` reports "
                    + "10 ms steps, i.e. about %.2f%% of a core over this window; differences of that size "
                    + "are quantisation, not signal.\n\n", 100.0 * 10 / preset.windowMs()));
        }
        List<String> names = VARIANTS.stream().map(Variant::name).toList();
        String pattern = names.get(0);

        Map<String, Map<String, double[]>> cells = new LinkedHashMap<>();
        Map<String, Stats.MannWhitney> tests = new LinkedHashMap<>();
        for (Scenario scenario : scenarios) {
            for (String[] metric : METRICS) {
                Map<String, double[]> values = new LinkedHashMap<>();
                for (String name : names) {
                    values.put(name, rows.stream()
                        .filter(r -> r.get("scenario").equals(scenario.name()) && r.get("variant").equals(name))
                        .mapToDouble(r -> parse(r.get(metric[0]))).filter(v -> !Double.isNaN(v)).toArray());
                }
                cells.put(scenario.name() + "|" + metric[0], values);
                for (String name : names.subList(1, names.size())) {
                    double[] a = values.get(pattern);
                    double[] b = values.get(name);
                    if (a.length > 0 && b.length > 0) {
                        tests.put(scenario.name() + "|" + metric[0] + "|" + name, Stats.mannWhitney(a, b));
                    }
                }
            }
        }
        List<String> primaryKeys = tests.keySet().stream()
            .filter(k -> PRIMARY.contains(k.split("\\|")[1])).toList();
        double[] adjusted = Stats.holm(primaryKeys.stream().mapToDouble(k -> tests.get(k).p()).toArray());
        Map<String, Double> holm = new LinkedHashMap<>();
        for (int i = 0; i < primaryKeys.size(); i++) {
            holm.put(primaryKeys.get(i), adjusted[i]);
        }

        for (Scenario scenario : scenarios) {
            md.append("## ").append(scenario.name()).append(" - ").append(scenario.description()).append("\n\n");
            md.append("| Metric |");
            names.forEach(n -> md.append(' ').append(n).append(" |"));
            names.subList(1, names.size()).forEach(n -> md.append(" p (").append(pattern).append(" vs ")
                .append(n).append(") |"));
            md.append("\n|---|");
            md.append("---|".repeat(2 * names.size() - 1)).append('\n');
            for (String[] metric : METRICS) {
                boolean primary = PRIMARY.contains(metric[0]);
                Map<String, double[]> values = cells.get(scenario.name() + "|" + metric[0]);
                md.append("| ").append(primary ? "**" + metric[1] + "** (primary, Holm)" : metric[1]).append(" |");
                for (double[] v : values.values()) {
                    md.append(v.length == 0 ? " n/a |" : " " + format(Stats.median(v)) + " ["
                        + format(Stats.iqr(v)) + "] |");
                }
                for (String name : names.subList(1, names.size())) {
                    String key = scenario.name() + "|" + metric[0] + "|" + name;
                    Stats.MannWhitney test = tests.get(key);
                    if (test == null) {
                        md.append(" n/a |");
                        continue;
                    }
                    double p = primary ? holm.get(key) : test.p();
                    md.append(' ').append(format(p)).append(primary && p < ALPHA ? "*" : "").append(" |");
                }
                md.append('\n');
            }
            md.append('\n');
        }
        return md.toString();
    }

    private static double parse(String value) {
        if (value == null || value.isBlank()) {
            return Double.NaN;
        }
        return Double.parseDouble(value);
    }

    private static String format(double value) {
        if (Double.isNaN(value)) {
            return "n/a";
        }
        double abs = Math.abs(value);
        return String.format(Locale.ROOT, abs >= 100 ? "%.0f" : abs >= 10 ? "%.1f" : abs >= 0.01 || abs == 0
            ? "%.2f" : "%.4f", value);
    }
}
