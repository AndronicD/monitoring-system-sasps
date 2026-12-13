package sasps.dashboard.mvc;

import sasps.contracts.Reading;
import sasps.dashboard.mvc.DashboardModel.MetricStatus;
import sasps.dashboard.mvc.DashboardModel.Snapshot;
import sasps.dashboard.mvc.DashboardModel.Status;
import sasps.dashboard.mvc.DashboardModel.Threshold;
import sasps.server.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * View: renders model objects as the dashboard JSON contract and resolves the browser files.
 * Knows nothing about HTTP. The page and shared files are identical for both variants;
 * {@code /dashboard/static/app/} maps to the variant's own client code.
 */
public final class DashboardView {
    private static final List<Status> COUNT_ORDER =
        List.of(Status.OK, Status.WARN, Status.CRIT, Status.UNKNOWN, Status.NONE);
    private static final Pattern SAFE_PATH =
        Pattern.compile("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*\\.(html|js|css)");
    private static final Map<String, String> CONTENT_TYPES = Map.of(
        "html", "text/html; charset=utf-8",
        "js", "text/javascript; charset=utf-8",
        "css", "text/css; charset=utf-8");

    private final String variant;
    private final Map<String, Asset> assets = new ConcurrentHashMap<>();

    public DashboardView(String variant) {
        this.variant = variant;
    }

    public record Asset(byte[] body, String contentType) {
    }

    public String snapshot(Snapshot snapshot) {
        StringBuilder json = new StringBuilder(4096)
            .append("{\"sequence\":").append(snapshot.sequence())
            .append(",\"timestamp\":").append(Json.quote(snapshot.timestamp().toString()))
            .append(",\"overall\":\"").append(snapshot.overall().name())
            .append("\",\"counts\":{");
        for (int i = 0; i < COUNT_ORDER.size(); i++) {
            Status status = COUNT_ORDER.get(i);
            json.append(i == 0 ? "\"" : ",\"").append(status.name()).append("\":").append(snapshot.counts().get(status));
        }
        json.append("},\"metrics\":[");
        for (int i = 0; i < snapshot.metrics().size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            metric(json, snapshot.metrics().get(i));
        }
        return json.append("]}").toString();
    }

    public String thresholds(List<Threshold> thresholds) {
        StringBuilder json = new StringBuilder(512).append("{\"thresholds\":[");
        for (int i = 0; i < thresholds.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            threshold(json, thresholds.get(i));
        }
        return json.append("]}").toString();
    }

    public String error(String message) {
        return "{\"error\":" + Json.quote(message) + "}";
    }

    /** {@code path} is the request path below {@code /dashboard}. */
    public Optional<Asset> asset(String path) {
        String resource;
        if (path.isEmpty() || path.equals("/")) {
            resource = "shared/index.html";
        } else if (path.startsWith("/static/shared/")) {
            resource = safe(path.substring("/static/shared/".length()), "shared/");
        } else if (path.startsWith("/static/app/")) {
            resource = safe(path.substring("/static/app/".length()), variant + "/");
        } else {
            return Optional.empty();
        }
        if (resource == null) {
            return Optional.empty();
        }
        Asset cached = assets.get(resource);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<Asset> loaded = load(resource);
        loaded.ifPresent(asset -> assets.put(resource, asset));
        return loaded;
    }

    private static void metric(StringBuilder json, MetricStatus status) {
        Reading reading = status.reading();
        json.append("{\"id\":").append(Json.quote(status.metric().id()))
            .append(",\"unit\":").append(Json.quote(status.metric().unit()))
            .append(",\"scope\":").append(Json.quote(status.metric().scope()))
            .append(",\"value\":").append(reading == null ? null : reading.value())
            .append(",\"unavailableReason\":")
            .append(Json.quote(reading == null ? "No reading in sample" : reading.unavailableReason()))
            .append(",\"status\":\"").append(status.status().name())
            .append("\",\"sinceSequence\":").append(status.sinceSequence())
            .append(",\"threshold\":");
        if (status.threshold() == null) {
            json.append("null");
        } else {
            threshold(json, status.threshold());
        }
        json.append('}');
    }

    private static void threshold(StringBuilder json, Threshold threshold) {
        json.append("{\"metric\":").append(Json.quote(threshold.metric()))
            .append(",\"warn\":").append(threshold.warn())
            .append(",\"crit\":").append(threshold.crit())
            .append(",\"direction\":\"").append(threshold.direction().wireName()).append("\"}");
    }

    private static String safe(String relative, String prefix) {
        return SAFE_PATH.matcher(relative).matches() ? prefix + relative : null;
    }

    private static Optional<Asset> load(String resource) {
        try (InputStream in = DashboardView.class.getResourceAsStream("/dashboard/" + resource)) {
            if (in == null) {
                return Optional.empty();
            }
            String extension = resource.substring(resource.lastIndexOf('.') + 1);
            return Optional.of(new Asset(in.readAllBytes(), CONTENT_TYPES.get(extension)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
