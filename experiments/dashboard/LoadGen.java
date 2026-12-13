import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Closed-loop load generator for the dashboard API. Each virtual client repeats what the browser
 * does on every poll: GET /dashboard/api/status, then GET /history?since=lastSequence.
 * With --write-ratio, a poll is replaced by a threshold PUT followed by status reads until the new
 * rule is visible (read-after-write latency).
 *
 * Run with the JDK source launcher (no build step), or let bench.py compile it:
 *   java experiments/dashboard/LoadGen.java --base http://127.0.0.1:8080 --clients 10 \
 *     --think-ms 1000 --warmup-s 5 --duration-s 10 --out raw.csv
 *
 * Prints MEASURE_START / MEASURE_END lines (epoch ms) so the runner can sample server CPU at the
 * window edges, and a final SUMMARY line. Raw rows: endpoint,latency_us,status,bytes.
 */
public final class LoadGen {
    private static final Pattern SEQUENCE = Pattern.compile("\"sequence\":(\\d+)");

    private final String base;
    private final int clients;
    private final long thinkMs;
    private final long burstPeriodMs;
    private final double writeRatio;
    private final HttpClient http;
    private volatile boolean recording;
    private volatile boolean stopped;

    private LoadGen(Map<String, String> args) {
        base = args.getOrDefault("base", "http://127.0.0.1:8080");
        clients = Integer.parseInt(args.getOrDefault("clients", "1"));
        thinkMs = Long.parseLong(args.getOrDefault("think-ms", "1000"));
        burstPeriodMs = Long.parseLong(args.getOrDefault("burst-period-ms", "0"));
        writeRatio = Double.parseDouble(args.getOrDefault("write-ratio", "0"));
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).executor(Executors.newFixedThreadPool(4)).build();
    }

    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new HashMap<>();
        for (int i = 0; i + 1 < argv.length; i += 2) {
            args.put(argv[i].replaceFirst("^--", ""), argv[i + 1]);
        }
        LoadGen gen = new LoadGen(args);
        long warmupMs = Long.parseLong(args.getOrDefault("warmup-s", "5")) * 1000;
        long durationMs = Long.parseLong(args.getOrDefault("duration-s", "10")) * 1000;
        Path out = Path.of(args.getOrDefault("out", "loadgen-raw.csv"));

        List<Client> workers = new ArrayList<>();
        List<String> metrics = gen.metricIds();
        long origin = System.currentTimeMillis();
        for (int i = 0; i < gen.clients; i++) {
            Client client = gen.new Client(origin, metrics.get(i % metrics.size()));
            workers.add(client);
            client.thread.start();
        }
        Thread.sleep(warmupMs);
        gen.recording = true;
        long start = System.currentTimeMillis();
        System.out.println("MEASURE_START " + start);
        System.out.flush();
        Thread.sleep(durationMs);
        gen.recording = false;
        long end = System.currentTimeMillis();
        System.out.println("MEASURE_END " + end);
        System.out.flush();
        gen.stopped = true;
        for (Client client : workers) {
            client.thread.join(15_000);
        }

        long requests = 0;
        long errors = 0;
        Files.createDirectories(out.toAbsolutePath().getParent());
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(out))) {
            writer.println("endpoint,latency_us,status,bytes");
            for (Client client : workers) {
                for (Row row : client.rows) {
                    writer.println(row.endpoint + "," + row.latencyUs + "," + row.status + "," + row.bytes);
                    requests++;
                    if (row.status < 200 || row.status >= 300) {
                        errors++;
                    }
                }
            }
        }
        System.out.println("SUMMARY {\"requests\":" + requests + ",\"errors\":" + errors
            + ",\"windowStartMs\":" + start + ",\"windowEndMs\":" + end + "}");
        System.exit(0);
    }

    /** Metric ids from /metadata; each writing client owns one so concurrent writes never collide. */
    private List<String> metricIds() throws IOException, InterruptedException {
        String body = http.send(HttpRequest.newBuilder(URI.create(base + "/metadata")).build(),
            HttpResponse.BodyHandlers.ofString()).body();
        List<String> ids = new ArrayList<>();
        Matcher matcher = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(body);
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException("No metrics in /metadata");
        }
        return ids;
    }

    private record Row(String endpoint, long latencyUs, int status, int bytes) {
    }

    private final class Client {
        private final Thread thread;
        private final List<Row> rows = new ArrayList<>();
        private final long origin;
        private final String metric;
        private long lastSequence;

        Client(long origin, String metric) {
            this.origin = origin;
            this.metric = metric;
            this.thread = new Thread(this::loop, "loadgen-client");
        }

        private void loop() {
            while (!stopped) {
                try {
                    if (burstPeriodMs > 0) {
                        long now = System.currentTimeMillis();
                        long next = origin + ((now - origin) / burstPeriodMs + 1) * burstPeriodMs;
                        Thread.sleep(next - now);
                        if (stopped) {
                            return;
                        }
                    }
                    if (writeRatio > 0 && ThreadLocalRandom.current().nextDouble() < writeRatio) {
                        write();
                    } else {
                        poll();
                    }
                    if (burstPeriodMs == 0 && thinkMs > 0) {
                        Thread.sleep(thinkMs);
                    }
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        private void poll() {
            call("status", "GET", "/dashboard/api/status", null);
            Result history = call("history", "GET",
                lastSequence > 0 ? "/history?since=" + lastSequence : "/history", null);
            if (history.body != null) {
                Matcher matcher = SEQUENCE.matcher(history.body);
                while (matcher.find()) {
                    lastSequence = Math.max(lastSequence, Long.parseLong(matcher.group(1)));
                }
            }
        }

        /** Unique warn value per write, so read-after-write can recognise this write's rule. */
        private void write() {
            double warn = 1000 + ThreadLocalRandom.current().nextInt(1_000_000);
            String expected = "\"warn\":" + warn + ",\"crit\":" + (warn + 1);
            long started = System.nanoTime();
            Result put = call("put", "PUT", "/dashboard/api/thresholds",
                "{\"metric\":\"" + metric + "\",\"warn\":" + warn + ",\"crit\":" + (warn + 1) + "}");
            if (put.status != 200) {
                return;
            }
            for (int attempt = 0; attempt < 50 && !stopped; attempt++) {
                Result status = call("status", "GET", "/dashboard/api/status", null);
                if (status.body != null && status.body.contains(expected)) {
                    record("raw", (System.nanoTime() - started) / 1000, 200, 0);
                    return;
                }
            }
            record("raw", (System.nanoTime() - started) / 1000, 599, 0);
        }

        private Result call(String endpoint, String method, String path, String body) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
                .build();
            long started = System.nanoTime();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                long micros = (System.nanoTime() - started) / 1000;
                record(endpoint, micros, response.statusCode(), response.body().length());
                return new Result(response.statusCode(), response.body());
            } catch (IOException e) {
                record(endpoint, (System.nanoTime() - started) / 1000, 0, 0);
                return new Result(0, null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Result(0, null);
            }
        }

        private void record(String endpoint, long micros, int status, int bytes) {
            if (recording) {
                rows.add(new Row(endpoint, micros, status, bytes));
            }
        }
    }

    private record Result(int status, String body) {
    }
}
