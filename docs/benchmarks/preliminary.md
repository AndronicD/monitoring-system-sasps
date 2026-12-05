# Preliminary benchmark: event distribution (Observer vs Busy Polling)

Owner: Andronic Dragos Sebastian. This is the small pre-M3 run (`bash scripts/bench.sh`,
quick preset). The final evaluation uses `bash scripts/bench.sh --preset full`
(10 runs, 30 s windows), which is required for significance at alpha = 0.05.

## Takeaways

- **Hypothesis (idle CPU) holds in direction:** at idle, observer uses ~0.8% of a core;
  `polling-spin` uses ~200% (one spinning thread per subscriber, two subscribers) and
  `polling-sleep-5ms` about 2x the observer. In burst (6 subscribers) spinning reaches ~600%.
- **Alert latency is not worse with observer:** p99 matches `polling-spin` (6.3 vs 6.3 ms in
  high-frequency, 1.6 vs 1.7 ms in burst) and is about half of `polling-sleep-5ms`.
- **Polling with sleep loses data:** when samples arrive faster than the poll interval, the
  latest-slot design overwrites unseen samples: 77 samples / 12 alerts lost in high-frequency,
  ~18,000 samples / 973 alerts lost in burst. Observer and spin lost none.
- Delivery latency (publish to subscriber call) is lowest for spin (<1 us, it is already
  running), ~10-25 us for observer, and ~1.4-7 ms for sleep polling.
- With 3 runs per variant no p-value can go below 0.1 (exact test), so none is significant yet;
  the large, consistent gaps are what the full run is expected to confirm.
- Caveats: on macOS the network collector spawns `netstat` each sample, so idle/nominal
  run below their nominal rate (nominal: ~7.5 instead of 10 samples/s); high-frequency and
  burst use `--collectors synthetic` to isolate distribution cost. Burst reaches ~760 of
  the nominal 1000 samples/s (fixed-delay scheduling plus collection time).

Generated 2026-12-05T20:32:41.411365Z on Mac OS X aarch64, 16 logical CPUs, Java 21.0.8.

Each cell is the median [IQR] over 3 runs; every run is a fresh JVM (-Xms32m -Xmx64m), 2000 ms warm-up, 5000 ms measurement window. Variants run round-robin. p-values: two-sided Mann-Whitney U, observer vs the column variant, alpha = 0.05 (`*` = significant). With fewer than 4 runs per variant the exact test cannot reach p < 0.05, so this is a preliminary sanity check, not the final evaluation.

### idle - 1000 ms sampling, no spikes, no synthetic load

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| Process CPU (% of one core, OS-measured) | 0.79 [0.19] | 201 [0.50] | 1.79 [0.30] | 0.10 | 0.10 |
| Achieved sample rate (samples/s) | 0.99 [0.0050] | 0.99 [0.00] | 0.99 [0.0050] | 1.00 | 1.00 |
| Alert latency p50 (ms) | n/a | n/a | n/a | n/a | n/a |
| Alert latency p99 (ms) | n/a | n/a | n/a | n/a | n/a |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Delivery latency p99 (us) | 22.3 [3.54] | 0.70 [0.15] | 5462 [810] | 0.10 | 0.10 |
| Allocated (MB) | 2.16 [0.0002] | 2.16 [0.0009] | 2.16 [0.0049] | 0.80 | 0.20 |
| GC collections | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 11.0 [0.00] | 11.0 [0.00] | 11.0 [0.00] | 1.00 | 1.00 |
| Live threads | 12.0 [0.00] | 14.0 [0.00] | 14.0 [0.00] | 0.10 | 0.10 |

### nominal - 100 ms sampling, spike every 300 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| Process CPU (% of one core, OS-measured) | 3.97 [0.50] | 202 [0.50] | 4.57 [0.50] | 0.10 | 0.40 |
| Achieved sample rate (samples/s) | 7.48 [0.15] | 8.11 [0.01] | 7.69 [0.20] | 0.10 | 0.60 |
| Alert latency p50 (ms) | 75.0 [7.97] | 69.3 [3.22] | 74.5 [10.2] | 0.70 | 1.00 |
| Alert latency p99 (ms) | 130 [2.25] | 121 [2.18] | 132 [7.33] | 0.10 | 0.70 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Delivery latency p99 (us) | 37.4 [14.4] | 6.22 [2.70] | 6051 [13.2] | 0.10 | 0.10 |
| Allocated (MB) | 4.08 [0.03] | 4.26 [0.0002] | 4.12 [0.06] | 0.10 | 1.00 |
| GC collections | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 14.0 [0.00] | 14.0 [0.50] | 14.0 [0.50] | 1.00 | 1.00 |
| Live threads | 13.0 [0.00] | 15.0 [0.00] | 15.0 [0.00] | 0.10 | 0.10 |

### high-frequency - 5 ms sampling, synthetic collector only (100 metrics), spike every 20 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| Process CPU (% of one core, OS-measured) | 4.37 [0.69] | 202 [0.00] | 5.77 [0.59] | 0.10 | 0.20 |
| Achieved sample rate (samples/s) | 168 [2.00] | 167 [2.50] | 167 [0.50] | 1.00 | 0.90 |
| Alert latency p50 (ms) | 3.04 [0.37] | 3.18 [0.08] | 6.22 [0.03] | 0.70 | 0.10 |
| Alert latency p99 (ms) | 6.34 [0.03] | 6.30 [0.0055] | 12.0 [0.33] | 0.10 | 0.10 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 12.0 [2.50] | 1.00 | 0.10 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 77.0 [10.0] | 1.00 | 0.10 |
| Delivery latency p99 (us) | 24.1 [7.31] | 0.71 [0.06] | 6230 [21.7] | 0.10 | 0.10 |
| Allocated (MB) | 25.5 [0.26] | 25.3 [0.32] | 25.4 [0.14] | 0.70 | 1.00 |
| GC collections | 2.00 [0.00] | 2.00 [0.00] | 2.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 14.9 [0.17] | 14.7 [0.62] | 15.7 [0.08] | 0.70 | 0.10 |
| Live threads | 12.0 [0.00] | 14.0 [0.00] | 14.0 [0.00] | 0.10 | 0.10 |

### burst - 1 ms sampling, synthetic collector only (200 metrics), 4 extra subscribers, spike every 4 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| Process CPU (% of one core, OS-measured) | 10.3 [0.20] | 595 [2.50] | 13.3 [1.70] | 0.10 | 0.10 |
| Achieved sample rate (samples/s) | 759 [3.00] | 803 [8.50] | 762 [4.00] | 0.10 | 1.00 |
| Alert latency p50 (ms) | 0.77 [0.05] | 0.68 [0.0072] | 1.46 [0.10] | 0.10 | 0.10 |
| Alert latency p99 (ms) | 1.55 [0.23] | 1.67 [0.34] | 3.06 [1.48] | 1.00 | 0.10 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 973 [10.0] | 1.00 | 0.10 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 17977 [102] | 1.00 | 0.10 |
| Delivery latency p99 (us) | 11.0 [1.77] | 0.71 [0.15] | 1436 [204] | 0.10 | 0.10 |
| Allocated (MB) | 214 [0.79] | 225 [2.28] | 214 [0.93] | 0.10 | 0.70 |
| GC collections | 13.0 [0.50] | 14.0 [0.00] | 14.0 [0.00] | 0.40 | 0.40 |
| Heap used at end (MB) | 21.6 [4.54] | 10.9 [1.04] | 13.3 [1.70] | 0.20 | 0.40 |
| Live threads | 12.0 [0.00] | 18.0 [0.00] | 18.0 [0.00] | 0.10 | 0.10 |

