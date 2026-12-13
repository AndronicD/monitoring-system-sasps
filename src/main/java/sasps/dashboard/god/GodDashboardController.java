package sasps.dashboard.god;

import sasps.contracts.Metric;
import sasps.contracts.Reading;
import sasps.contracts.Sample;
import sasps.monitoring.demo.SampleHistory;
import sasps.server.Json;
import sasps.server.Query;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anti-pattern variant (God Controller): one class reads the data, owns the threshold state,
 * validates input, applies the status rules, builds JSON and serves static files.
 * Its HTTP/JSON behaviour is deliberately identical to the MVC variant.
 */
public final class GodDashboardController implements HttpHandler {
    private final SampleHistory history;
    private final List<Metric> metrics;
    private final Map<String, double[]> limits = new HashMap<>();
    private final Map<String, String> directions = new HashMap<>();
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();

    public GodDashboardController(SampleHistory history, List<Metric> metrics) {
        this.history = history;
        this.metrics = List.copyOf(metrics);
        for (Metric m : metrics) {
            switch (m.id()) {
                case "host.cpu.percent" -> {
                    limits.put(m.id(), new double[] {70, 90});
                    directions.put(m.id(), "above");
                }
                case "process.cpu.percent" -> {
                    limits.put(m.id(), new double[] {50, 80});
                    directions.put(m.id(), "above");
                }
                case "jvm.heap.used.bytes" -> {
                    limits.put(m.id(), new double[] {48 * 1024 * 1024, 58 * 1024 * 1024});
                    directions.put(m.id(), "above");
                }
                case "jvm.threads.live" -> {
                    limits.put(m.id(), new double[] {50, 100});
                    directions.put(m.id(), "above");
                }
                default -> {
                }
            }
        }
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String query = exchange.getRequestURI().getRawQuery();
            try {
                if (path.equals("/dashboard/api/status")) {
                    if (!method.equals("GET")) {
                        exchange.getResponseHeaders().set("Allow", "GET");
                        send(exchange, 405, "application/json; charset=utf-8", "no-store",
                            "{\"error\":\"Method not allowed\"}");
                        return;
                    }
                    String scope = Query.parse(query, Set.of("scope")).getOrDefault("scope", "all");
                    boolean knownScope = scope.equals("all");
                    for (Metric m : metrics) {
                        if (m.scope().equals(scope) || m.scope().startsWith(scope + "/")) {
                            knownScope = true;
                        }
                    }
                    if (!knownScope) {
                        throw new IllegalArgumentException("Unknown scope: " + scope);
                    }
                    List<Sample> samples = history.snapshot();
                    if (samples.isEmpty()) {
                        send(exchange, 503, "application/json; charset=utf-8", "no-store",
                            "{\"error\":\"Waiting for first sample\"}");
                        return;
                    }
                    Sample latest = samples.get(samples.size() - 1);
                    Map<String, double[]> limitsCopy;
                    Map<String, String> directionsCopy;
                    synchronized (this) {
                        limitsCopy = Map.copyOf(limits);
                        directionsCopy = Map.copyOf(directions);
                    }
                    int ok = 0;
                    int warn = 0;
                    int crit = 0;
                    int unknown = 0;
                    int none = 0;
                    String overall = "NONE";
                    List<String> order = List.of("NONE", "OK", "UNKNOWN", "WARN", "CRIT");
                    StringBuilder out = new StringBuilder();
                    for (Metric m : metrics) {
                        if (!scope.equals("all") && !m.scope().equals(scope) && !m.scope().startsWith(scope + "/")) {
                            continue;
                        }
                        double[] limit = limitsCopy.get(m.id());
                        String direction = directionsCopy.get(m.id());
                        Reading reading = latest.readings().get(m.id());
                        String status;
                        if (limit == null) {
                            status = "NONE";
                        } else if (reading == null || reading.value() == null) {
                            status = "UNKNOWN";
                        } else if (direction.equals("above") ? reading.value() >= limit[1] : reading.value() <= limit[1]) {
                            status = "CRIT";
                        } else if (direction.equals("above") ? reading.value() >= limit[0] : reading.value() <= limit[0]) {
                            status = "WARN";
                        } else {
                            status = "OK";
                        }
                        long since = samples.get(0).sequence();
                        for (int i = samples.size() - 1; i >= 0; i--) {
                            Reading old = samples.get(i).readings().get(m.id());
                            String oldStatus;
                            if (limit == null) {
                                oldStatus = "NONE";
                            } else if (old == null || old.value() == null) {
                                oldStatus = "UNKNOWN";
                            } else if (direction.equals("above") ? old.value() >= limit[1] : old.value() <= limit[1]) {
                                oldStatus = "CRIT";
                            } else if (direction.equals("above") ? old.value() >= limit[0] : old.value() <= limit[0]) {
                                oldStatus = "WARN";
                            } else {
                                oldStatus = "OK";
                            }
                            if (!oldStatus.equals(status)) {
                                since = samples.get(i + 1).sequence();
                                break;
                            }
                        }
                        switch (status) {
                            case "OK" -> ok++;
                            case "WARN" -> warn++;
                            case "CRIT" -> crit++;
                            case "UNKNOWN" -> unknown++;
                            default -> none++;
                        }
                        if (order.indexOf(status) > order.indexOf(overall)) {
                            overall = status;
                        }
                        if (out.length() > 0) {
                            out.append(',');
                        }
                        out.append("{\"id\":").append(Json.quote(m.id()))
                            .append(",\"unit\":").append(Json.quote(m.unit()))
                            .append(",\"scope\":").append(Json.quote(m.scope()))
                            .append(",\"value\":").append(reading == null ? null : reading.value())
                            .append(",\"unavailableReason\":")
                            .append(Json.quote(reading == null ? "No reading in sample" : reading.unavailableReason()))
                            .append(",\"status\":").append(Json.quote(status))
                            .append(",\"sinceSequence\":").append(since)
                            .append(",\"threshold\":");
                        if (limit == null) {
                            out.append("null");
                        } else {
                            out.append("{\"metric\":").append(Json.quote(m.id()))
                                .append(",\"warn\":").append(limit[0])
                                .append(",\"crit\":").append(limit[1])
                                .append(",\"direction\":").append(Json.quote(direction)).append('}');
                        }
                        out.append('}');
                    }
                    send(exchange, 200, "application/json; charset=utf-8", "no-store",
                        "{\"sequence\":" + latest.sequence()
                            + ",\"timestamp\":" + Json.quote(latest.timestamp().toString())
                            + ",\"overall\":" + Json.quote(overall)
                            + ",\"counts\":{\"OK\":" + ok + ",\"WARN\":" + warn + ",\"CRIT\":" + crit
                            + ",\"UNKNOWN\":" + unknown + ",\"NONE\":" + none + "}"
                            + ",\"metrics\":[" + out + "]}");
                } else if (path.equals("/dashboard/api/thresholds")) {
                    if (method.equals("PUT")) {
                        Query.parse(query, Set.of());
                        byte[] body = exchange.getRequestBody().readNBytes(4097);
                        if (body.length > 4096) {
                            send(exchange, 413, "application/json; charset=utf-8", "no-store",
                                "{\"error\":\"Request body too large\"}");
                            return;
                        }
                        Map<String, Object> fields = Json.parseFlatObject(new String(body, StandardCharsets.UTF_8));
                        for (String field : fields.keySet()) {
                            if (!field.equals("metric") && !field.equals("warn") && !field.equals("crit")
                                && !field.equals("direction")) {
                                throw new IllegalArgumentException("Unknown field: " + field);
                            }
                        }
                        if (!(fields.get("metric") instanceof String metric)) {
                            throw new IllegalArgumentException("metric must be a string");
                        }
                        if (!(fields.get("warn") instanceof Double warnValue)) {
                            throw new IllegalArgumentException("warn must be a number");
                        }
                        if (!(fields.get("crit") instanceof Double critValue)) {
                            throw new IllegalArgumentException("crit must be a number");
                        }
                        Object direction = fields.getOrDefault("direction", "above");
                        if (!"above".equals(direction) && !"below".equals(direction)) {
                            throw new IllegalArgumentException("direction must be \"above\" or \"below\"");
                        }
                        if (!Double.isFinite(warnValue)) {
                            throw new IllegalArgumentException("warn must be a finite number");
                        }
                        if (!Double.isFinite(critValue)) {
                            throw new IllegalArgumentException("crit must be a finite number");
                        }
                        if (direction.equals("above") && warnValue > critValue) {
                            throw new IllegalArgumentException("For direction above, warn must be <= crit");
                        }
                        if (direction.equals("below") && warnValue < critValue) {
                            throw new IllegalArgumentException("For direction below, warn must be >= crit");
                        }
                        boolean known = false;
                        for (Metric m : metrics) {
                            if (m.id().equals(metric)) {
                                known = true;
                            }
                        }
                        if (!known) {
                            throw new IllegalArgumentException("Unknown metric: " + metric);
                        }
                        synchronized (this) {
                            limits.put(metric, new double[] {warnValue, critValue});
                            directions.put(metric, (String) direction);
                        }
                    } else if (method.equals("DELETE")) {
                        String metric = Query.parse(query, Set.of("metric")).get("metric");
                        if (metric == null) {
                            throw new IllegalArgumentException("metric is required");
                        }
                        boolean removed;
                        synchronized (this) {
                            removed = limits.remove(metric) != null;
                            directions.remove(metric);
                        }
                        if (!removed) {
                            send(exchange, 404, "application/json; charset=utf-8", "no-store",
                                "{\"error\":" + Json.quote("No threshold for metric: " + metric) + "}");
                            return;
                        }
                    } else if (method.equals("GET")) {
                        Query.parse(query, Set.of());
                    } else {
                        exchange.getResponseHeaders().set("Allow", "GET, PUT, DELETE");
                        send(exchange, 405, "application/json; charset=utf-8", "no-store",
                            "{\"error\":\"Method not allowed\"}");
                        return;
                    }
                    List<String> items = new ArrayList<>();
                    synchronized (this) {
                        for (Metric m : metrics) {
                            double[] limit = limits.get(m.id());
                            if (limit != null) {
                                items.add("{\"metric\":" + Json.quote(m.id()) + ",\"warn\":" + limit[0]
                                    + ",\"crit\":" + limit[1] + ",\"direction\":"
                                    + Json.quote(directions.get(m.id())) + "}");
                            }
                        }
                    }
                    send(exchange, 200, "application/json; charset=utf-8", "no-store",
                        "{\"thresholds\":[" + String.join(",", items) + "]}");
                } else {
                    if (!method.equals("GET")) {
                        exchange.getResponseHeaders().set("Allow", "GET");
                        send(exchange, 405, "application/json; charset=utf-8", "no-store",
                            "{\"error\":\"Method not allowed\"}");
                        return;
                    }
                    String rest = path.substring("/dashboard".length());
                    String resource = null;
                    if (rest.isEmpty() || rest.equals("/")) {
                        resource = "shared/index.html";
                    } else if (rest.startsWith("/static/shared/")
                        && rest.substring(15).matches("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*\\.(html|js|css)")) {
                        resource = "shared/" + rest.substring(15);
                    } else if (rest.startsWith("/static/app/")
                        && rest.substring(12).matches("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*\\.(html|js|css)")) {
                        resource = "god/" + rest.substring(12);
                    }
                    byte[] content = resource == null ? null : files.get(resource);
                    if (resource != null && content == null) {
                        try (InputStream in = getClass().getResourceAsStream("/dashboard/" + resource)) {
                            if (in != null) {
                                content = in.readAllBytes();
                                files.put(resource, content);
                            }
                        }
                    }
                    if (content == null) {
                        send(exchange, 404, "application/json; charset=utf-8", "no-store",
                            "{\"error\":\"Unknown dashboard endpoint\"}");
                        return;
                    }
                    String type = resource.endsWith(".html") ? "text/html; charset=utf-8"
                        : resource.endsWith(".css") ? "text/css; charset=utf-8" : "text/javascript; charset=utf-8";
                    exchange.getResponseHeaders().set("Content-Type", type);
                    exchange.getResponseHeaders().set("Cache-Control", "no-cache");
                    exchange.getResponseHeaders().set("X-Dashboard-Variant", "god");
                    exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                    exchange.sendResponseHeaders(200, content.length);
                    exchange.getResponseBody().write(content);
                }
            } catch (IllegalArgumentException e) {
                send(exchange, 400, "application/json; charset=utf-8", "no-store",
                    "{\"error\":" + Json.quote(e.getMessage()) + "}");
            }
        }
    }

    private static void send(HttpExchange exchange, int status, String type, String cache, String body)
        throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", cache);
        exchange.getResponseHeaders().set("X-Dashboard-Variant", "god");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
