package sasps.distribution;

import sasps.contracts.Sample;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Pattern: Observer / Publish-Subscribe. The publisher pushes each sample to every registered
 * subscriber as soon as it exists, so an idle system spends no CPU checking for new data and no
 * sample is skipped. Delivery is synchronous on the publishing thread; one failing subscriber is
 * isolated so the others still receive the sample.
 */
public final class ObserverDistributor implements EventDistributor {
    private final List<Named> subscribers = new CopyOnWriteArrayList<>();
    private final DeliveryStats stats = new DeliveryStats();

    @Override
    public String variant() {
        return "observer";
    }

    @Override
    public void subscribe(String name, Consumer<Sample> subscriber) {
        subscribers.add(new Named(name, subscriber));
    }

    @Override
    public void publish(Sample sample) {
        long publishedNanos = System.nanoTime();
        stats.published();
        for (Named subscriber : subscribers) {
            stats.delivered(System.nanoTime() - publishedNanos);
            try {
                subscriber.consumer().accept(sample);
            } catch (RuntimeException e) {
                stats.failed();
                System.err.println("SUBSCRIBER_FAILED " + subscriber.name() + ": " + e);
            }
        }
    }

    @Override
    public DeliveryStats stats() {
        return stats;
    }

    @Override
    public void close() {
        subscribers.clear();
    }

    private record Named(String name, Consumer<Sample> consumer) {
    }
}
