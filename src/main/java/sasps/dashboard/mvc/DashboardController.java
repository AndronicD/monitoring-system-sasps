package sasps.dashboard.mvc;

import sasps.dashboard.mvc.DashboardModel.Direction;
import sasps.dashboard.mvc.DashboardModel.Snapshot;
import sasps.dashboard.mvc.DashboardModel.Threshold;
import sasps.server.Json;
import sasps.server.Query;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Controller: translates HTTP requests into model calls and picks the view; holds no dashboard state. */
public final class DashboardController implements HttpHandler {
    public static final String VARIANT = "mvc";
    private static final int MAX_BODY_BYTES = 4096;
    private static final String JSON = "application/json; charset=utf-8";
    private static final Set<String> THRESHOLD_FIELDS = Set.of("metric", "warn", "crit", "direction");
    private static final Set<String> GET = Set.of("GET");
    private static final Set<String> GET_PUT_DELETE = Set.of("GET", "PUT", "DELETE");

    private final DashboardModel model;
    private final DashboardView view;

    public DashboardController(DashboardModel model, DashboardView view) {
        this.model = model;
        this.view = view;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            try {
                switch (path) {
                    case "/dashboard/api/status" -> {
                        if (allow(exchange, method, GET, "GET")) {
                            status(exchange);
                        }
                    }
                    case "/dashboard/api/thresholds" -> {
                        if (allow(exchange, method, GET_PUT_DELETE, "GET, PUT, DELETE")) {
                            thresholds(exchange, method);
                        }
                    }
                    default -> {
                        if (allow(exchange, method, GET, "GET")) {
                            asset(exchange, path.substring("/dashboard".length()));
                        }
                    }
                }
            } catch (IllegalArgumentException e) {
                sendJson(exchange, 400, view.error(e.getMessage()));
            }
        }
    }

    private void status(HttpExchange exchange) throws IOException {
        Map<String, String> params = Query.parse(exchange.getRequestURI().getRawQuery(), Set.of("scope"));
        String scope = params.getOrDefault("scope", DashboardModel.ALL_SCOPES);
        if (!model.isKnownScope(scope)) {
            throw new IllegalArgumentException("Unknown scope: " + scope);
        }
        Optional<Snapshot> snapshot = model.snapshot(scope);
        if (snapshot.isEmpty()) {
            sendJson(exchange, 503, view.error("Waiting for first sample"));
            return;
        }
        sendJson(exchange, 200, view.snapshot(snapshot.get()));
    }

    private void thresholds(HttpExchange exchange, String method) throws IOException {
        String rawQuery = exchange.getRequestURI().getRawQuery();
        switch (method) {
            case "PUT" -> {
                Query.parse(rawQuery, Set.of());
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                if (body.length > MAX_BODY_BYTES) {
                    sendJson(exchange, 413, view.error("Request body too large"));
                    return;
                }
                model.putThreshold(parseThreshold(new String(body, StandardCharsets.UTF_8)));
            }
            case "DELETE" -> {
                String metric = Query.parse(rawQuery, Set.of("metric")).get("metric");
                if (metric == null) {
                    throw new IllegalArgumentException("metric is required");
                }
                if (!model.removeThreshold(metric)) {
                    sendJson(exchange, 404, view.error("No threshold for metric: " + metric));
                    return;
                }
            }
            default -> Query.parse(rawQuery, Set.of());
        }
        sendJson(exchange, 200, view.thresholds(model.thresholds()));
    }

    private static Threshold parseThreshold(String body) {
        Map<String, Object> fields = Json.parseFlatObject(body);
        for (String field : fields.keySet()) {
            if (!THRESHOLD_FIELDS.contains(field)) {
                throw new IllegalArgumentException("Unknown field: " + field);
            }
        }
        if (!(fields.get("metric") instanceof String metric)) {
            throw new IllegalArgumentException("metric must be a string");
        }
        if (!(fields.get("warn") instanceof Double warn)) {
            throw new IllegalArgumentException("warn must be a number");
        }
        if (!(fields.get("crit") instanceof Double crit)) {
            throw new IllegalArgumentException("crit must be a number");
        }
        Object direction = fields.getOrDefault("direction", Direction.ABOVE.wireName());
        if (!(direction instanceof String directionName)) {
            throw new IllegalArgumentException("direction must be \"above\" or \"below\"");
        }
        return new Threshold(metric, warn, crit, Direction.fromWireName(directionName));
    }

    private void asset(HttpExchange exchange, String path) throws IOException {
        Optional<DashboardView.Asset> asset = view.asset(path);
        if (asset.isEmpty()) {
            sendJson(exchange, 404, view.error("Unknown dashboard endpoint"));
            return;
        }
        send(exchange, 200, asset.get().contentType(), "no-cache", asset.get().body());
    }

    private boolean allow(HttpExchange exchange, String method, Set<String> methods, String allowHeader)
        throws IOException {
        if (methods.contains(method)) {
            return true;
        }
        exchange.getResponseHeaders().set("Allow", allowHeader);
        sendJson(exchange, 405, view.error("Method not allowed"));
        return false;
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        send(exchange, status, JSON, "no-store", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String contentType, String cache,
                             byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", cache);
        exchange.getResponseHeaders().set("X-Dashboard-Variant", VARIANT);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
