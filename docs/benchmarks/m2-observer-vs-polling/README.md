# M2 results: Observer vs Busy Polling (latest run)

Owner: Andronic Dragos Sebastian. Latest quick-preset run of the event-distribution
benchmark, executed in Docker on 2026-12-13. The methodology and the earlier run are in
[../m2-preliminary-test.md](../m2-preliminary-test.md).

Reproduce:

    docker build -f demo/Dockerfile -t sasps-monitor-demo .
    docker run --rm -v "$PWD/out:/out" sasps-monitor-demo bash scripts/bench.sh --preset quick --out /out

Files:

- [summary-quick.md](summary-quick.md) - median [IQR] per scenario and variant, with p-values
- [results-quick.csv](results-quick.csv) - one row per run (36 runs: 4 scenarios x 3 variants x 3 runs)
- [cpu-by-scenario.png](cpu-by-scenario.png) - process CPU per scenario (log scale)
- [slides-m2-event-distribution.pptx](slides-m2-event-distribution.pptx) - M2 presentation slides for this comparison (Romanian)

## Results (medians over 3 runs)

| Scenario | Metric | Observer | Polling, spin | Polling, 5 ms |
|---|---|---|---|---|
| idle | CPU (% of one core) | **0.6** | 200 | 1.4 |
| nominal | CPU | **4.6** | 202 | 5.2 |
| | Alert latency p99 | 97.7 ms | 99.6 ms | 105 ms |
| high-frequency | CPU | **3.8** | 203 | 4.6 |
| | Alert latency p99 | 6.15 ms | 6.10 ms | 11.0 ms |
| | Alerts missed | **0** | 0 | 12 (of ~250) |
| burst | CPU | **6.8** | 593 | 7.6 |
| | Alert latency p99 | **1.36 ms** | 1.85 ms | 2.31 ms |
| | Alerts missed | **0** | 0 | 983 (of ~1200) |

![CPU by scenario](cpu-by-scenario.png)

## Observations

- Spin polling keeps one core busy per subscriber, even when idle (~2 cores; ~6 in burst
  with 6 subscribers).
- Polling with a 5 ms pause costs almost as little CPU as Observer, but loses alerts when
  events arrive faster than it checks: ~5% in high-frequency, ~80% in burst.
- Observer has the lowest CPU in every scenario, misses no alerts, and its alert latency
  p99 matches or beats both polling variants.

With 3 runs per variant the exact Mann-Whitney test cannot reach p < 0.05; the final
evaluation (M3) uses `--preset full` (10 runs).
