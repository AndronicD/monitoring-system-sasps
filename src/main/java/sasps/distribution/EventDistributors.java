package sasps.distribution;

public final class EventDistributors {
    private EventDistributors() {
    }

    public static EventDistributor create(String variant, long pollIntervalMs) {
        return switch (variant) {
            case "observer" -> new ObserverDistributor();
            case "polling" -> new BusyPollingDistributor(pollIntervalMs);
            default -> throw new IllegalArgumentException("Unknown event-distribution variant: " + variant);
        };
    }
}
