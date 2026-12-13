package sasps.server;

import sasps.contracts.Sample;
import sasps.monitoring.demo.MetricService;
import sasps.monitoring.demo.SampleHistory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class MonitorServer implements AutoCloseable {
    private static final Set<String> BUILT_IN =
        Set.of("/", "/health", "/metadata", "/metrics", "/history", "/work");
    /** Prefixes only {@link #addHandler} may claim (the M2 browser dashboard owns /dashboard). */
    private static final Set<String> RESERVED_PREFIXES = Set.of("/dashboard");
    private static final Pattern PREFIX = Pattern.compile("(/[A-Za-z0-9_-]+)+");
    private final HttpServer server;
    private final ExecutorService executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(64), new ThreadPoolExecutor.CallerRunsPolicy());
    private final SampleHistory history;
    private final MetricService service;
    private final String metadata;
    private final AtomicLong workRequests = new AtomicLong();
    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final Map<String, HttpHandler> handlers = new ConcurrentHashMap<>();

    public MonitorServer(String bindAddress, int port, SampleHistory history, MetricService service,
                         String metadata) throws IOException {
        this.history = history;
        this.service = service;
        this.metadata = metadata;
        server = HttpServer.create(new InetSocketAddress(bindAddress, port), 32);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    /**
     * Registers an extra GET endpoint so components (alerts, benchmark probe, dashboard) can expose
     * data without editing the dispatcher. Built-in paths cannot be replaced.
     */
    public void addRoute(String path, String contentType, Supplier<String> body) {
        if (BUILT_IN.contains(path) || handlerFor(path) != null || reservedPrefixOf(path) != null
                || routes.putIfAbsent(path, new Route(contentType, body)) != null) {
            throw new IllegalArgumentException("Route already registered: " + path);
        }
    }

    /**
     * Registers a full handler for {@code prefix} and everything below it ({@code /prefix} and
     * {@code /prefix/...}, not {@code /prefixX}). Unlike {@link #addRoute} the handler sees every
     * method, the query string and sets its own status and headers, so components with a richer API
     * (e.g. the dashboard's PUT/DELETE thresholds) plug in here. It runs before the GET-only rule.
     */
    public void addHandler(String prefix, HttpHandler handler) {
        if (!PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("Handler prefix must look like /name[/name...]: " + prefix);
        }
        boolean overlaps = BUILT_IN.stream().anyMatch(p -> !p.equals("/") && covers(prefix, p))
            || routes.keySet().stream().anyMatch(p -> covers(prefix, p))
            || handlers.keySet().stream().anyMatch(p -> covers(prefix, p) || covers(p, prefix));
        if (overlaps || handlers.putIfAbsent(prefix, handler) != null) {
            throw new IllegalArgumentException("Handler prefix overlaps an existing endpoint: " + prefix);
        }
    }

    private static boolean covers(String prefix, String path) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private HttpHandler handlerFor(String path) {
        for (Map.Entry<String, HttpHandler> entry : handlers.entrySet()) {
            if (covers(entry.getKey(), path)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String reservedPrefixOf(String path) {
        return RESERVED_PREFIXES.stream().filter(p -> covers(p, path)).findFirst().orElse(null);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            HttpHandler handler = handlerFor(path);
            if (handler != null) {
                handler.handle(exchange);
                return;
            }
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                send(exchange, 405, "{\"error\":\"GET only\"}");
                return;
            }
            Route route = routes.get(path);
            if (route != null) {
                send(exchange, 200, route.contentType(), route.body().get());
                return;
            }
            switch (path) {
                case "/health" -> health(exchange);
                case "/metadata" -> send(exchange, 200, metadata);
                case "/metrics" -> {
                    Sample latest = history.latest();
                    send(exchange, latest == null ? 503 : 200,
                        latest == null ? "{\"error\":\"Waiting for first sample\"}" : Json.sample(latest));
                }
                case "/history" -> history(exchange);
                case "/work" -> work(exchange);
                case "/" -> send(exchange, 200, index());
                default -> send(exchange, 404, "{\"error\":\"Unknown endpoint\"}");
            }
        } catch (IOException e) {
            System.err.println("HTTP_IO_FAILED: " + e.getMessage());
            throw e;
        }
    }

    private void health(HttpExchange exchange) throws IOException {
        boolean ready = history.latest() != null && service.lastError() == null;
        send(exchange, ready ? 200 : 503, "{\"status\":" + Json.quote(ready ? "ok" : "not_ready")
            + ",\"samplingError\":" + Json.quote(service.lastError())
            + ",\"workRequests\":" + workRequests.get()
            + ",\"note\":\"Per-metric availability is reported in /metrics\"}");
    }

    /** Built-in endpoints plus every route and handler registered by components, sorted. */
    private String index() {
        List<String> endpoints = new ArrayList<>(List.of("/health", "/metadata", "/metrics", "/history",
            "/history?since=SEQ&limit=N", "/work?iterations=500000"));
        endpoints.addAll(new TreeSet<>(routes.keySet()));
        endpoints.addAll(new TreeSet<>(handlers.keySet()));
        return endpoints.stream().map(Json::quote)
            .collect(Collectors.joining(",", "{\"application\":\"Resource monitor\",\"endpoints\":[", "]}"));
    }

    /** {@code since} returns only samples newer than a sequence; {@code limit} keeps the newest N. */
    private void history(HttpExchange exchange) throws IOException {
        long since;
        long limit;
        try {
            Map<String, String> params = Query.parse(exchange.getRequestURI().getRawQuery(),
                Set.of("since", "limit"));
            since = Query.longParam(params, "since", 0, 0, Long.MAX_VALUE);
            limit = Query.longParam(params, "limit", history.capacity(), 1, history.capacity());
        } catch (IllegalArgumentException e) {
            send(exchange, 400, "{\"error\":" + Json.quote(e.getMessage()) + "}");
            return;
        }
        List<Sample> samples = history.snapshot().stream().filter(s -> s.sequence() > since).toList();
        send(exchange, 200, Json.history(samples.subList((int) Math.max(0, samples.size() - limit),
            samples.size())));
    }

    private void work(HttpExchange exchange) throws IOException {
        int iterations = 500_000;
        String query = exchange.getRequestURI().getRawQuery();
        if (query != null) {
            if (!query.matches("iterations=[0-9]{1,8}")) {
                send(exchange, 400, "{\"error\":\"Expected iterations=1..5000000\"}");
                return;
            }
            iterations = Integer.parseInt(query.substring("iterations=".length()));
            if (iterations < 1 || iterations > 5_000_000) {
                send(exchange, 400, "{\"error\":\"Iterations must be 1..5000000\"}");
                return;
            }
        }
        byte[] scratch = new byte[256 * 1024];
        long checksum = 1;
        for (int i = 0; i < iterations; i++) {
            checksum = checksum * 1_664_525 + 1_013_904_223;
            scratch[i & (scratch.length - 1)] = (byte) checksum;
        }
        for (byte value : scratch) {
            checksum += value;
        }
        long count = workRequests.incrementAndGet();
        send(exchange, 200, "{\"checksum\":" + checksum + ",\"allocatedBytes\":" + scratch.length
            + ",\"iterations\":" + iterations + ",\"workRequests\":" + count + "}");
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", body);
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private record Route(String contentType, Supplier<String> body) {
    }
}
