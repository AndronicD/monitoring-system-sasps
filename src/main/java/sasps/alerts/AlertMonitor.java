package sasps.alerts;

import sasps.contracts.Reading;
import sasps.contracts.Sample;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Sample subscriber that evaluates threshold rules. Edge-triggered: a rule alerts once when its
 * metric crosses above the threshold and re-arms only after a sample at or below it. Unavailable
 * readings leave the rule state unchanged.
 */
public final class AlertMonitor implements Consumer<Sample> {
    private final List<AlertRule> rules;
    private final boolean[] firing;
    private final int capacity;
    private final ArrayDeque<Alert> recent = new ArrayDeque<>();
    private final List<Consumer<Alert>> listeners = new CopyOnWriteArrayList<>();
    private long total;

    public AlertMonitor(List<AlertRule> rules, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Alert capacity must be positive");
        }
        this.rules = List.copyOf(rules);
        this.firing = new boolean[this.rules.size()];
        this.capacity = capacity;
    }

    public void onAlert(Consumer<Alert> listener) {
        listeners.add(listener);
    }

    @Override
    public synchronized void accept(Sample sample) {
        long now = System.nanoTime();
        for (int i = 0; i < rules.size(); i++) {
            AlertRule rule = rules.get(i);
            Reading reading = sample.readings().get(rule.metricId());
            if (reading == null || reading.value() == null) {
                continue;
            }
            boolean above = reading.value() > rule.threshold();
            if (above && !firing[i]) {
                Alert alert = new Alert(rule, reading.value(), sample.sequence(), sample.timestamp(), now);
                record(alert);
                for (Consumer<Alert> listener : listeners) {
                    listener.accept(alert);
                }
            }
            firing[i] = above;
        }
    }

    private synchronized void record(Alert alert) {
        total++;
        if (recent.size() == capacity) {
            recent.removeFirst();
        }
        recent.addLast(alert);
    }

    public synchronized List<Alert> recent() {
        return List.copyOf(recent);
    }

    public synchronized long total() {
        return total;
    }

    public List<AlertRule> rules() {
        return rules;
    }
}
