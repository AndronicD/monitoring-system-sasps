package sasps.server;

import sasps.contracts.MetricCollector;
import sasps.contracts.Reading;
import sasps.contracts.Sample;
import sasps.distribution.ObserverDistributor;
import sasps.monitoring.demo.MetricService;
import sasps.monitoring.demo.SampleHistory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static sasps.TestSuite.check;
import static sasps.TestSuite.constantCollector;
import static sasps.TestSuite.expect;
import static sasps.TestSuite.sample;

public final class ServerTests {
    private ServerTests() {
    }

    public static void run() throws Exception {
        json();
        http();
    }

    private static void json() {
        check(Json.quote("\"\\\n\t\u0001").equals("\"\\\"\\\\\\n\\t\\u0001\""), "JSON escaping");
        check(Json.quote(null).equals("null"), "JSON null");
        String encoded = Json.sample(sample(1));
        check(encoded.contains("\"value\":1.0"), "Sample numeric value");
        check(encoded.contains("\"timestamp\":\"2026-01-01T00:00:00Z\""), "Sample timestamp");
        Sample unavailable = new Sample(1, Instant.EPOCH, 0, 0,
            Map.of("x", Reading.unavailable("not supported")));
        check(Json.sample(unavailable).contains("\"value\":null"), "JSON unavailable reading");
        check(Json.sample(unavailable).contains("\"unavailableReason\":\"not supported\""),
            "JSON unavailable reason");
        Sample uptime = new Sample(1, Instant.EPOCH, 0, 0,
            Map.of("jvm.uptime.ms", Reading.available(3_000_000_000L)));
        check(Json.sample(uptime).contains("\"jvm.uptime.ms\":{\"value\":3.0E9,"
            + "\"unavailableReason\":null}"), "Large values serialize as available JSON numbers");
        check(Json.history(List.of(sample(1), sample(2))).startsWith("[{")
            && Json.history(List.of()).equals("[]"), "History JSON array");
        Map<String, Object> parsed = Json.parseFlatObject(
            " {\"s\":\"a\\\"\\u00e9\",\"n\":-1.5e2,\"t\":true,\"z\":null} ");
        check(parsed.get("s").equals("a\"\u00e9") && parsed.get("n").equals(-150.0)
            && parsed.get("t").equals(true) && parsed.containsKey("z") && parsed.get("z") == null,
            "Flat JSON object parsing");
        check(Json.parseFlatObject("{}").isEmpty(), "Empty JSON object");
        for (String invalid : List.of("", "[]", "{\"a\":{}}", "{\"a\":1} x", "{\"a\":1,\"a\":2}", "{\"a\":01x}",
            "{\"a\":\"unterminated}", "{a:1}")) {
            expect(IllegalArgumentException.class, () -> Json.parseFlatObject(invalid));
        }
        check(Query.parse("a=1&b=x%20y", Set.of("a", "b")).equals(Map.of("a", "1", "b", "x y")),
            "Query decoding");
        check(Query.parse(null, Set.of()).isEmpty(), "Missing query");
        expect(IllegalArgumentException.class, () -> Query.parse("a=1&a=2", Set.of("a")));
        expect(IllegalArgumentException.class, () -> Query.parse("c=1", Set.of("a")));
        expect(IllegalArgumentException.class, () -> Query.parse("a", Set.of("a")));
    }

    private static void http() throws Exception {
        SampleHistory history = new SampleHistory(2);
        ObserverDistributor bus = new ObserverDistributor();
        bus.subscribe("history", history);
        MetricCollector collector = constantCollector();
        try (MetricService service = new MetricService(List.of(collector), bus, 1000);
             MonitorServer server = new MonitorServer("127.0.0.1", 0, history, service,
                 Json.metadata(List.of(collector), 1000, 2, "test", Map.of("event-distribution", "observer")))) {
            server.addRoute("/extra", "text/plain; charset=utf-8", () -> "extra-ok");
            expect(IllegalArgumentException.class, () -> server.addRoute("/extra", "text/plain", () -> ""));
            expect(IllegalArgumentException.class, () -> server.addRoute("/metrics", "text/plain", () -> ""));
            expect(IllegalArgumentException.class, () -> server.addRoute("/dashboard", "text/plain", () -> ""));
            expect(IllegalArgumentException.class, () -> server.addRoute("/dashboard/x", "text/plain", () -> ""));
            server.addHandler("/dashboard", exchange -> {
                byte[] reply = (exchange.getRequestMethod() + " " + exchange.getRequestURI()).getBytes();
                exchange.sendResponseHeaders(201, reply.length);
                exchange.getResponseBody().write(reply);
            });
            expect(IllegalArgumentException.class, () -> server.addHandler("/dashboard", exchange -> { }));
            expect(IllegalArgumentException.class, () -> server.addHandler("/dashboard/api", exchange -> { }));
            expect(IllegalArgumentException.class, () -> server.addHandler("/metrics", exchange -> { }));
            expect(IllegalArgumentException.class, () -> server.addHandler("/extra", exchange -> { }));
            expect(IllegalArgumentException.class, () -> server.addHandler("/", exchange -> { }));
            expect(IllegalArgumentException.class, () -> server.addHandler("/a/", exchange -> { }));
            server.start();
            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + server.port();
            check(get(client, base + "/health").statusCode() == 503, "Not ready before sample");
            check(get(client, base + "/metrics").statusCode() == 503, "No invented initial sample");
            service.sampleOnce();
            service.sampleOnce();
            check(get(client, base + "/health").statusCode() == 200, "Ready after sample");
            check(get(client, base + "/metrics").body().contains("\"sequence\":2"), "Metrics endpoint");
            check(get(client, base + "/metadata").body().contains("\"scope\":\"test\""), "Metadata endpoint");
            check(get(client, base + "/metadata").body().contains("\"historyCapacity\":2"),
                "Metadata reports the history bound");
            check(get(client, base + "/history").body().startsWith("["), "History endpoint");
            check(get(client, base + "/history?since=1").body().contains("\"sequence\":2")
                && !get(client, base + "/history?since=1").body().contains("\"sequence\":1,"),
                "History since returns only newer samples");
            check(get(client, base + "/history?since=2").body().equals("[]"), "History since latest is empty");
            check(get(client, base + "/history?limit=1").body().startsWith("[{\"sequence\":2,")
                && !get(client, base + "/history?limit=1").body().contains("\"sequence\":1,"),
                "History limit keeps the newest samples");
            for (String invalid : List.of("limit=0", "limit=3", "since=-1", "since=x", "other=1", "since=1&since=2")) {
                check(get(client, base + "/history?" + invalid).statusCode() == 400, "Reject history " + invalid);
            }
            String index = get(client, base + "/").body();
            check(index.contains("\"/history?since=SEQ&limit=N\"") && index.contains("\"/extra\"")
                && index.contains("\"/dashboard\""), "Index lists built-in, route and handler endpoints");
            check(get(client, base + "/metadata").body().contains("\"variants\":{\"event-distribution\":\"observer\"}"),
                "Metadata reports selected variants");
            HttpResponse<String> extra = get(client, base + "/extra");
            check(extra.body().equals("extra-ok")
                && extra.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"),
                "Registered routes are served with their content type");
            check(get(client, base + "/work?iterations=10").body().contains("\"allocatedBytes\":262144"),
                "Real bounded allocation workload");
            check(get(client, base + "/work?iterations=0").statusCode() == 400, "Reject zero workload");
            check(get(client, base + "/work?iterations=5000001").statusCode() == 400, "Bound workload");
            check(get(client, base + "/work?iterations=bad").statusCode() == 400, "Reject invalid workload");
            check(get(client, base + "/work?x=1").statusCode() == 400, "Reject unknown query");
            check(get(client, base + "/health").body().contains("\"workRequests\":1"),
                "Health counts served workload requests");
            check(get(client, base + "/metrics-extra").statusCode() == 404, "Exact endpoint matching");
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/work"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            check(response.statusCode() == 405, "Reject unsupported HTTP methods");
            check(response.headers().firstValue("Allow").orElse("").equals("GET"), "Allow header");
            HttpResponse<String> put = client.send(HttpRequest.newBuilder(URI.create(base + "/dashboard/api/x?a=1"))
                .PUT(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            check(put.statusCode() == 201 && put.body().equals("PUT /dashboard/api/x?a=1"),
                "Prefix handlers get any method, the query and set their own status");
            check(get(client, base + "/dashboard").statusCode() == 201, "Prefix handler serves the prefix itself");
            check(get(client, base + "/dashboardX").statusCode() == 404, "Prefix handler does not match /prefixX");
        }
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
