# Event distribution benchmark (quick)

Generated 2026-12-13T19:27:33.996848591Z on Linux aarch64, 16 logical CPUs, Java 17.0.21.1.

Each cell is the median [IQR] over 3 runs; every run is a fresh JVM (-Xms32m -Xmx64m), 2000 ms warm-up, 5000 ms measurement window. Variants run round-robin. p-values: two-sided Mann-Whitney U, observer vs the column variant, alpha = 0.05. **Primary** metrics (Process CPU (% of one core, OS-measured), Alert latency p99 (ms)) are the pre-registered hypothesis tests: their p-values are Holm-adjusted as one family across all scenarios and contrasts, and `*` marks significance after correction. Other metrics are exploratory: raw p-values, no correction, no `*`. With fewer than 4 runs per variant the exact test cannot reach p < 0.05, so this is a preliminary sanity check, not the final evaluation.

## idle - 1000 ms sampling, no spikes, no synthetic load

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| **Process CPU (% of one core, OS-measured)** (primary, Holm) | 0.60 [0.30] | 200 [0.50] | 1.40 [0.10] | 1.00 | 1.00 |
| **Alert latency p99 (ms)** (primary, Holm) | n/a | n/a | n/a | n/a | n/a |
| Achieved sample rate (samples/s) | 0.99 [0.0050] | 1.00 [0.00] | 1.00 [0.00] | 0.40 | 0.40 |
| Alert latency p50 (ms) | n/a | n/a | n/a | n/a | n/a |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Delivery latency p99 (us) | 31.8 [10.6] | 1.24 [1.51] | 5623 [789] | 0.10 | 0.10 |
| Allocated (MB) | 2.78 [0.0000] | 2.78 [0.0000] | 2.78 [0.0000] | 0.30 | 0.60 |
| GC collections | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 11.9 [0.00] | 11.9 [0.00] | 11.9 [0.00] | 1.00 | 1.00 |
| Live threads | 11.0 [0.00] | 13.0 [0.00] | 13.0 [0.00] | 0.10 | 0.10 |

## nominal - 100 ms sampling, spike every 300 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| **Process CPU (% of one core, OS-measured)** (primary, Holm) | 4.60 [0.30] | 202 [0.50] | 5.20 [0.00] | 1.00 | 1.00 |
| **Alert latency p99 (ms)** (primary, Holm) | 97.7 [1.98] | 99.6 [3.78] | 105 [0.95] | 1.00 | 1.00 |
| Achieved sample rate (samples/s) | 9.75 [0.0050] | 9.77 [0.10] | 9.75 [0.0050] | 0.10 | 1.00 |
| Alert latency p50 (ms) | 46.9 [4.69] | 54.0 [4.24] | 68.0 [7.24] | 0.20 | 0.10 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 0.00 [0.00] | 1.00 | 1.00 |
| Delivery latency p99 (us) | 85.7 [15.5] | 2.01 [0.24] | 5862 [32.6] | 0.10 | 0.10 |
| Allocated (MB) | 11.6 [0.0001] | 11.6 [0.10] | 11.6 [0.0000] | 0.10 | 0.10 |
| GC collections | 1.00 [0.00] | 1.00 [0.00] | 1.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 12.7 [0.05] | 13.7 [0.50] | 13.7 [1.00] | 0.30 | 0.50 |
| Live threads | 12.0 [0.00] | 14.0 [0.00] | 14.0 [0.00] | 0.10 | 0.10 |

## high-frequency - 5 ms sampling, synthetic collector only (100 metrics), spike every 20 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| **Process CPU (% of one core, OS-measured)** (primary, Holm) | 3.80 [0.50] | 203 [0.00] | 4.60 [0.20] | 1.00 | 1.00 |
| **Alert latency p99 (ms)** (primary, Holm) | 6.15 [0.06] | 6.10 [0.15] | 11.0 [0.33] | 1.00 | 1.00 |
| Achieved sample rate (samples/s) | 177 [1.00] | 179 [3.00] | 178 [1.00] | 0.30 | 1.00 |
| Alert latency p50 (ms) | 2.85 [0.13] | 2.96 [0.05] | 5.83 [0.10] | 0.70 | 0.10 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 12.0 [0.50] | 1.00 | 0.10 |
| Samples missed by subscribers | 0.00 [0.00] | 0.00 [0.00] | 75.0 [6.00] | 1.00 | 0.10 |
| Delivery latency p99 (us) | 11.8 [1.36] | 1.29 [0.33] | 6081 [81.7] | 0.10 | 0.10 |
| Allocated (MB) | 26.5 [0.12] | 26.7 [0.43] | 26.5 [0.10] | 0.40 | 1.00 |
| GC collections | 2.00 [0.50] | 2.00 [0.00] | 2.00 [0.00] | 1.00 | 1.00 |
| Heap used at end (MB) | 5.73 [6.97] | 6.78 [0.46] | 6.77 [0.05] | 0.70 | 0.70 |
| Live threads | 12.0 [0.00] | 14.0 [0.00] | 14.0 [0.00] | 0.10 | 0.10 |

## burst - 1 ms sampling, synthetic collector only (200 metrics), 4 extra subscribers, spike every 4 ms

| Metric | observer | polling-spin | polling-sleep-5ms | p (observer vs polling-spin) | p (observer vs polling-sleep-5ms) |
|---|---|---|---|---|---|
| **Process CPU (% of one core, OS-measured)** (primary, Holm) | 6.80 [0.40] | 593 [1.50] | 7.60 [0.40] | 1.00 | 1.00 |
| **Alert latency p99 (ms)** (primary, Holm) | 1.36 [0.03] | 1.85 [0.07] | 2.31 [0.11] | 1.00 | 1.00 |
| Achieved sample rate (samples/s) | 827 [3.00] | 851 [1.00] | 838 [2.50] | 0.10 | 0.10 |
| Alert latency p50 (ms) | 0.64 [0.03] | 0.60 [0.0091] | 1.16 [0.01] | 0.20 | 0.10 |
| Alerts missed | 0.00 [0.00] | 0.00 [0.00] | 983 [3.50] | 1.00 | 0.10 |
| Samples missed by subscribers | 0.00 [0.00] | 1.00 [1.00] | 19708 [80.5] | 0.40 | 0.10 |
| Delivery latency p99 (us) | 10.4 [1.85] | 0.79 [0.10] | 1320 [6.39] | 0.10 | 0.10 |
| Allocated (MB) | 230 [0.77] | 237 [0.33] | 232 [0.93] | 0.10 | 0.10 |
| GC collections | 15.0 [0.50] | 16.0 [0.50] | 16.0 [0.50] | 0.30 | 0.30 |
| Heap used at end (MB) | 13.0 [4.43] | 11.9 [2.84] | 15.4 [4.02] | 1.00 | 0.70 |
| Live threads | 12.0 [0.00] | 18.0 [0.00] | 18.0 [0.00] | 0.10 | 0.10 |

