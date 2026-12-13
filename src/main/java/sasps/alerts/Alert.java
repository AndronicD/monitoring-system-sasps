package sasps.alerts;

import java.time.Instant;

/** detectedNanos is System.nanoTime() when the subscriber saw the crossing, for latency maths. */
public record Alert(AlertRule rule, double value, long sampleSequence, Instant sampleTimestamp,
                    long detectedNanos) {
}
