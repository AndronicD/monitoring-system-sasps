package sasps.server;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Strict query-string parsing shared by every endpoint that accepts parameters. */
public final class Query {
    private Query() {
    }

    public static Map<String, String> parse(String rawQuery, Set<String> allowed) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Map.of();
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&", -1)) {
            int split = pair.indexOf('=');
            if (split <= 0) {
                throw new IllegalArgumentException("Malformed query parameter: " + pair);
            }
            String key = decode(pair.substring(0, split));
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown query parameter: " + key);
            }
            if (params.put(key, decode(pair.substring(split + 1))) != null) {
                throw new IllegalArgumentException("Duplicate query parameter: " + key);
            }
        }
        return Collections.unmodifiableMap(params);
    }

    public static long longParam(Map<String, String> params, String key, long fallback, long min, long max) {
        String text = params.get(key);
        if (text == null) {
            return fallback;
        }
        if (!text.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException(key + " must be an integer in " + min + ".." + max);
        }
        long value = Long.parseLong(text);
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " must be an integer in " + min + ".." + max);
        }
        return value;
    }

    private static String decode(String text) {
        return URLDecoder.decode(text, StandardCharsets.UTF_8);
    }
}
