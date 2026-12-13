package sasps.dashboard;

import sasps.Main;
import sasps.contracts.Metric;
import sasps.contracts.Reading;
import sasps.contracts.Sample;
import sasps.distribution.ObserverDistributor;
import sasps.monitoring.demo.MetricService;
import sasps.monitoring.demo.SampleHistory;
import sasps.server.MonitorServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static sasps.TestSuite.check;
import static sasps.TestSuite.constantCollector;

/**
 * One contract, run against both variants: every API response must match the expectations and
 * be byte-identical between MVC and God Controller, so only the internal structure differs.
 */
public final class DashboardTests {
    private static final List<Metric> METRICS = List.of(
        new Metric("host.cpu.percent", "%", "host", "fixture", "CPU"),
        new Metric("host.network.rx.bytes.per.second", "bytes/s", "host/interface", "fixture", "Network"),
        new Metric("jvm.heap.used.bytes", "bytes", "process", "fixture", "Heap"),
        new Metric("jvm.threads.live", "threads", "process", "fixture", "Threads"));
    private static final String CPU_THRESHOLD = "{\"metric\":\"host.cpu.percent\",\"warn\":70.0,\"crit\":90.0,"
        + "\"direction\":\"above\"}";

    private DashboardTests() {
    }

    public static void run() throws Exception {
        List<String> mvc = contract("mvc");
        List<String> god = contract("god");
        check(mvc.size() == god.size(), "Both variants answered the same requests");
        for (int i = 0; i < mvc.size(); i++) {
            check(mvc.get(i).equals(god.get(i)), "Identical responses between variants:\n" + mvc.get(i) + "\n" + god.get(i));
        }
    }

    private static List<String> contract(String variant) throws Exception {
        SampleHistory history = new SampleHistory(5);
        ObserverDistributor bus = new ObserverDistributor();
        bus.subscribe("history", history);
        try (MetricService service = new MetricService(List.of(constantCollector()), bus, 1000);
             MonitorServer server = new MonitorServer("127.0.0.1", 0, history, service, "{}")) {
            server.addHandler("/dashboard", Main.dashboard(variant, history, METRICS));
            server.start();
            Client client = new Client("http://127.0.0.1:" + server.port(), variant);

            check(client.send("GET", "/dashboard/api/status", null).statusCode() == 503,
                variant + ": status waits for the first sample");
            bus.publish(sample(1, 50.0, null, 10_485_760.0, 60.0));
            bus.publish(sample(2, 75.0, 100.0, 10_485_760.0, 60.0));
            bus.publish(sample(3, 95.0, 100.0, 10_485_760.0, null));

            status(client, variant);
            thresholds(client, variant);
            methodsAndAssets(client, variant);
            return client.transcript;
        }
    }

    private static void status(Client client, String variant) throws Exception {
        HttpResponse<String> response = client.send("GET", "/dashboard/api/status", null);
        String body = response.body();
        check(response.statusCode() == 200, variant + ": status 200");
        check(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
            variant + ": JSON content type");
        check(response.headers().firstValue("X-Dashboard-Variant").orElse("").equals(variant),
            variant + ": variant header");
        check(body.startsWith("{\"sequence\":3,\"timestamp\":\"2026-01-01T00:00:03Z\",\"overall\":\"CRIT\","
            + "\"counts\":{\"OK\":1,\"WARN\":0,\"CRIT\":1,\"UNKNOWN\":1,\"NONE\":1}"), variant + ": summary " + body);
        check(body.contains("{\"id\":\"host.cpu.percent\",\"unit\":\"%\",\"scope\":\"host\",\"value\":95.0,"
            + "\"unavailableReason\":null,\"status\":\"CRIT\",\"sinceSequence\":3,\"threshold\":" + CPU_THRESHOLD + "}"),
            variant + ": CRIT at the crit limit, since the first crossing sample");
        check(body.contains("\"value\":100.0,\"unavailableReason\":null,\"status\":\"NONE\",\"sinceSequence\":1,"
            + "\"threshold\":null"), variant + ": metric without rule has NONE");
        check(body.contains("\"value\":1.048576E7,\"unavailableReason\":null,\"status\":\"OK\",\"sinceSequence\":1"),
            variant + ": OK below warn for the whole history");
        check(body.contains("\"value\":null,\"unavailableReason\":\"fixture gap\",\"status\":\"UNKNOWN\","
            + "\"sinceSequence\":3"), variant + ": unavailable reading with a rule is UNKNOWN");

        String host = client.send("GET", "/dashboard/api/status?scope=host", null).body();
        check(host.contains("host.cpu.percent") && host.contains("host.network") && !host.contains("jvm."),
            variant + ": host scope includes host/interface");
        String iface = client.send("GET", "/dashboard/api/status?scope=host%2Finterface", null).body();
        check(iface.contains("host.network") && !iface.contains("host.cpu"), variant + ": exact sub-scope");
        String process = client.send("GET", "/dashboard/api/status?scope=process", null).body();
        check(process.contains("\"overall\":\"UNKNOWN\"") && !process.contains("host."),
            variant + ": overall is computed over the filtered metrics");
        expectError(client, "GET", "/dashboard/api/status?scope=hos", null, 400, "Unknown scope: hos");
        expectError(client, "GET", "/dashboard/api/status?other=1", null, 400, "Unknown query parameter: other");
    }

    private static void thresholds(Client client, String variant) throws Exception {
        String initial = client.send("GET", "/dashboard/api/thresholds", null).body();
        check(initial.startsWith("{\"thresholds\":[" + CPU_THRESHOLD + ",{\"metric\":\"jvm.heap.used.bytes\""),
            variant + ": defaults listed in metadata order");

        check(client.send("PUT", "/dashboard/api/thresholds",
            "{\"metric\":\"host.cpu.percent\",\"warn\":95,\"crit\":99}").statusCode() == 200, variant + ": PUT");
        check(client.send("GET", "/dashboard/api/status", null).body().contains(
            "\"value\":95.0,\"unavailableReason\":null,\"status\":\"WARN\",\"sinceSequence\":3"),
            variant + ": value equal to warn is WARN; default direction is above");
        String below = client.send("PUT", "/dashboard/api/thresholds",
            "{\"metric\":\"host.network.rx.bytes.per.second\",\"warn\":200,\"crit\":100,\"direction\":\"below\"}").body();
        check(below.contains("{\"metric\":\"host.network.rx.bytes.per.second\",\"warn\":200.0,\"crit\":100.0,"
            + "\"direction\":\"below\"}"), variant + ": PUT returns the stored rules");
        check(client.send("GET", "/dashboard/api/status", null).body().contains(
            "\"value\":100.0,\"unavailableReason\":null,\"status\":\"CRIT\",\"sinceSequence\":2"),
            variant + ": below rule; the earlier unavailable sample ends the run");

        String cpu = "{\"metric\":\"host.cpu.percent\",";
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":10,\"crit\":5}", 400,
            "For direction above, warn must be <= crit");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":5,\"crit\":10,\"direction\":\"below\"}",
            400, "For direction below, warn must be >= crit");
        expectError(client, "PUT", "/dashboard/api/thresholds", "{\"metric\":\"nope\",\"warn\":1,\"crit\":2}", 400,
            "Unknown metric: nope");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":1,\"crit\":2,\"extra\":1}", 400,
            "Unknown field: extra");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":\"1\",\"crit\":2}", 400,
            "warn must be a number");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":1}", 400, "crit must be a number");
        expectError(client, "PUT", "/dashboard/api/thresholds", "{\"warn\":1,\"crit\":2}", 400,
            "metric must be a string");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":1,\"crit\":2,\"direction\":\"up\"}",
            400, "direction must be \\\"above\\\" or \\\"below\\\"");
        expectError(client, "PUT", "/dashboard/api/thresholds", cpu + "\"warn\":1e999,\"crit\":2}", 400,
            "warn must be a finite number");
        expectError(client, "PUT", "/dashboard/api/thresholds?x=1", cpu + "\"warn\":1,\"crit\":2}", 400,
            "Unknown query parameter: x");
        HttpResponse<String> invalid = client.send("PUT", "/dashboard/api/thresholds", "not json");
        check(invalid.statusCode() == 400 && invalid.body().startsWith("{\"error\":\"Invalid JSON"),
            variant + ": malformed JSON");
        expectError(client, "PUT", "/dashboard/api/thresholds", " ".repeat(5000) + "{}", 413, "Request body too large");

        expectError(client, "DELETE", "/dashboard/api/thresholds", null, 400, "metric is required");
        expectError(client, "DELETE", "/dashboard/api/thresholds?metric=host.ram.total.bytes", null, 404,
            "No threshold for metric: host.ram.total.bytes");
        HttpResponse<String> deleted = client.send("DELETE", "/dashboard/api/thresholds?metric=jvm.threads.live", null);
        check(deleted.statusCode() == 200 && !deleted.body().contains("jvm.threads.live"), variant + ": DELETE");
        check(client.send("GET", "/dashboard/api/status", null).body().contains(
            "\"value\":null,\"unavailableReason\":\"fixture gap\",\"status\":\"NONE\""),
            variant + ": deleting the rule makes the metric NONE");
    }

    private static void methodsAndAssets(Client client, String variant) throws Exception {
        HttpResponse<String> post = expectError(client, "POST", "/dashboard/api/status", null, 405, "Method not allowed");
        check(post.headers().firstValue("Allow").orElse("").equals("GET"), variant + ": status Allow header");
        HttpResponse<String> patch = expectError(client, "PATCH", "/dashboard/api/thresholds", "{}", 405,
            "Method not allowed");
        check(patch.headers().firstValue("Allow").orElse("").equals("GET, PUT, DELETE"),
            variant + ": thresholds Allow header");
        expectError(client, "POST", "/dashboard", null, 405, "Method not allowed");

        for (String page : List.of("/dashboard", "/dashboard/")) {
            HttpResponse<String> html = client.send("GET", page, null);
            check(html.statusCode() == 200 && html.headers().firstValue("Content-Type").orElse("").startsWith("text/html")
                && html.body().contains("/dashboard/static/app/controller.js"), variant + ": page " + page);
        }
        HttpResponse<String> css = client.send("GET", "/dashboard/static/shared/style.css", null);
        check(css.statusCode() == 200 && css.headers().firstValue("Content-Type").orElse("").startsWith("text/css"),
            variant + ": shared CSS");
        HttpResponse<String> app = client.sendUnrecorded("/dashboard/static/app/controller.js");
        check(app.statusCode() == 200 && app.headers().firstValue("Content-Type").orElse("").startsWith("text/javascript")
            && app.body().contains(variant.equals("mvc") ? "new DashboardController" : "God Controller"),
            variant + ": the app path serves this variant's own client");
        for (String missing : List.of("/dashboard/static/app/%2e%2e/god/controller.js", "/dashboard/static/shared/style.txt",
            "/dashboard/static/app/missing.js", "/dashboard/nope")) {
            expectError(client, "GET", missing, null, 404, "Unknown dashboard endpoint");
        }
    }

    private static HttpResponse<String> expectError(Client client, String method, String path, String body,
                                                    int status, String message) throws Exception {
        HttpResponse<String> response = client.send(method, path, body);
        check(response.statusCode() == status && response.body().equals("{\"error\":\"" + message + "\"}"),
            client.variant + ": " + method + " " + path + " -> " + response.statusCode() + " " + response.body());
        return response;
    }

    private static Sample sample(long sequence, Double cpu, Double network, Double heap, Double threads) {
        Map<String, Reading> readings = new LinkedHashMap<>();
        readings.put("host.cpu.percent", reading(cpu));
        readings.put("host.network.rx.bytes.per.second", reading(network));
        readings.put("jvm.heap.used.bytes", reading(heap));
        readings.put("jvm.threads.live", reading(threads));
        return new Sample(sequence, Instant.parse("2026-01-01T00:00:0" + sequence + "Z"), 1000, 0.1, readings);
    }

    private static Reading reading(Double value) {
        return value == null ? Reading.unavailable("fixture gap") : Reading.available(value);
    }

    /** Records every API exchange so the two variants' transcripts can be compared. */
    private static final class Client {
        private final HttpClient http = HttpClient.newHttpClient();
        private final String base;
        private final String variant;
        private final List<String> transcript = new ArrayList<>();

        Client(String base, String variant) {
            this.base = base;
            this.variant = variant;
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
            transcript.add(method + " " + path + " -> " + response.statusCode() + " "
                + response.headers().firstValue("Allow").orElse("") + " "
                + response.headers().firstValue("Content-Type").orElse("") + " " + response.body());
            return response;
        }

        HttpResponse<String> sendUnrecorded(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create(base + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        }
    }
}
