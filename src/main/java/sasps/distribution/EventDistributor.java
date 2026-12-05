package sasps.distribution;

import sasps.contracts.Sample;

import java.util.function.Consumer;

/**
 * Hands each published sample to every subscriber. Both variants share this interface so the
 * benchmark changes a single factor: how a subscriber learns that a new sample exists.
 */
public interface EventDistributor extends AutoCloseable {
    String variant();

    void subscribe(String name, Consumer<Sample> subscriber);

    void publish(Sample sample);

    DeliveryStats stats();

    @Override
    void close();
}
