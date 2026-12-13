package sasps.server;

import sasps.alerts.Alert;
import sasps.contracts.Metric;
import sasps.contracts.MetricCollector;
import sasps.contracts.Reading;
import sasps.contracts.Sample;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class Json {
    private Json() {
    }

    public static String quote(String text) {
        if (text == null) {
            return "null";
        }
        StringBuilder json = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (c < 0x20) {
                        json.append(String.format("\\u%04x", (int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
        return json.append('"').toString();
    }

    public static String sample(Sample sample) {
        String values = sample.readings().entrySet().stream().map(Json::reading)
            .collect(Collectors.joining(","));
        return "{\"sequence\":" + sample.sequence() + ",\"timestamp\":" + quote(sample.timestamp().toString())
            + ",\"intervalMs\":" + sample.intervalMs()
            + ",\"measurementDurationMs\":" + sample.measurementDurationMs()
            + ",\"readings\":{" + values + "}}";
    }

    private static String reading(Map.Entry<String, Reading> entry) {
        Reading reading = entry.getValue();
        return quote(entry.getKey()) + ":{\"value\":" + reading.value()
            + ",\"unavailableReason\":" + quote(reading.unavailableReason()) + "}";
    }

    public static String history(List<Sample> samples) {
        return samples.stream().map(Json::sample).collect(Collectors.joining(",", "[", "]"));
    }

    public static String metadata(List<MetricCollector> collectors, int intervalMs,
                                  int historyCapacity, String interfaceName) {
        return metadata(collectors, intervalMs, historyCapacity, interfaceName, Map.of());
    }

    public static String metadata(List<MetricCollector> collectors, int intervalMs, int historyCapacity,
                                  String interfaceName, Map<String, String> variants) {
        String selected = new java.util.TreeMap<>(variants).entrySet().stream()
            .map(e -> quote(e.getKey()) + ":" + quote(e.getValue()))
            .collect(Collectors.joining(",", "{", "}"));
        String metrics = collectors.stream().flatMap(c -> c.metrics().stream()).map(Json::metric)
            .collect(Collectors.joining(",", "[", "]"));
        return "{\"samplingDelayMs\":" + intervalMs + ",\"historyCapacity\":" + historyCapacity
            + ",\"networkInterface\":" + quote(interfaceName)
            + ",\"os\":" + quote(System.getProperty("os.name"))
            + ",\"javaVersion\":" + quote(System.getProperty("java.version"))
            + ",\"logicalProcessors\":" + Runtime.getRuntime().availableProcessors()
            + ",\"processNetwork\":\"unavailable: no per-process network counters in standard JDK\""
            + ",\"variants\":" + selected
            + ",\"metrics\":" + metrics + "}";
    }

    public static String alerts(List<Alert> alerts, long total) {
        String items = alerts.stream().map(a -> "{\"rule\":" + quote(a.rule().toString())
                + ",\"metric\":" + quote(a.rule().metricId()) + ",\"value\":" + a.value()
                + ",\"threshold\":" + a.rule().threshold() + ",\"sampleSequence\":" + a.sampleSequence()
                + ",\"sampleTimestamp\":" + quote(a.sampleTimestamp().toString()) + "}")
            .collect(Collectors.joining(",", "[", "]"));
        return "{\"total\":" + total + ",\"recent\":" + items + "}";
    }

    /**
     * Parses a flat JSON object whose values are strings, numbers, booleans or null.
     * Nested objects and arrays are rejected; request bodies in this API never need them.
     */
    public static Map<String, Object> parseFlatObject(String text) {
        return new FlatObjectReader(text).read();
    }

    private static final class FlatObjectReader {
        private final String text;
        private int pos;

        FlatObjectReader(String text) {
            this.text = text == null ? "" : text;
        }

        Map<String, Object> read() {
            Map<String, Object> values = new LinkedHashMap<>();
            expect('{');
            if (peek() == '}') {
                pos++;
            } else {
                do {
                    String key = string();
                    expect(':');
                    if (values.containsKey(key)) {
                        throw error("Duplicate field " + key);
                    }
                    values.put(key, value());
                } while (consume(','));
                expect('}');
            }
            if (peek() != 0) {
                throw error("Trailing content");
            }
            return values;
        }

        private Object value() {
            char c = peek();
            if (c == '"') {
                return string();
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                int start = pos;
                while (pos < text.length() && "+-0123456789.eE".indexOf(text.charAt(pos)) >= 0) {
                    pos++;
                }
                try {
                    return Double.parseDouble(text.substring(start, pos));
                } catch (NumberFormatException e) {
                    throw error("Invalid number");
                }
            }
            for (String literal : new String[] {"true", "false", "null"}) {
                if (text.startsWith(literal, pos)) {
                    pos += literal.length();
                    return literal.equals("null") ? null : Boolean.valueOf(literal);
                }
            }
            throw error("Expected a string, number, boolean or null");
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw error("Control character in string");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos >= text.length()) {
                    break;
                }
                char escaped = text.charAt(pos++);
                switch (escaped) {
                    case '"', '\\', '/' -> out.append(escaped);
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        if (pos + 4 > text.length()) {
                            throw error("Truncated unicode escape");
                        }
                        try {
                            out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        } catch (NumberFormatException e) {
                            throw error("Invalid unicode escape");
                        }
                        pos += 4;
                    }
                    default -> throw error("Invalid escape");
                }
            }
            throw error("Unterminated string");
        }

        private boolean consume(char c) {
            if (peek() == c) {
                pos++;
                return true;
            }
            return false;
        }

        private void expect(char c) {
            if (!consume(c)) {
                throw error("Expected '" + c + "'");
            }
        }

        private char peek() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
            return pos < text.length() ? text.charAt(pos) : 0;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("Invalid JSON at " + pos + ": " + message);
        }
    }

    private static String metric(Metric metric) {
        return "{\"id\":" + quote(metric.id()) + ",\"unit\":" + quote(metric.unit())
            + ",\"scope\":" + quote(metric.scope()) + ",\"source\":" + quote(metric.source())
            + ",\"meaning\":" + quote(metric.meaning()) + "}";
    }
}
