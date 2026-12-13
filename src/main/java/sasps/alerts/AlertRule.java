package sasps.alerts;

/** Fires when a metric rises strictly above a threshold. Parsed from "metric.id>threshold". */
public record AlertRule(String metricId, double threshold) {
    public AlertRule {
        if (metricId == null || metricId.isBlank() || !Double.isFinite(threshold)) {
            throw new IllegalArgumentException("Alert rule needs a metric id and a finite threshold");
        }
    }

    public static AlertRule parse(String text) {
        int separator = text.indexOf('>');
        if (separator <= 0 || separator == text.length() - 1) {
            throw new IllegalArgumentException("Expected METRIC>THRESHOLD, got: " + text);
        }
        return new AlertRule(text.substring(0, separator).trim(),
            Double.parseDouble(text.substring(separator + 1).trim()));
    }

    @Override
    public String toString() {
        return metricId + ">" + threshold;
    }
}
