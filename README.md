# Monitoring System - SASPS

Java web server that monitors its own process and the host machine: CPU, RAM, network,
JVM heap, GC, JVM threads and uptime. It samples every second, distributes each sample to
subscribers (history, alerts), keeps the last 60, and serves them over HTTP.

It is the shared base for the SASPS project: each team member's component has a
**pattern** and an **antipattern** variant selected at startup with `--variant`, and a
benchmark mode plus harness measures them under identical conditions.

Needs JDK 17+, Bash, and Python 3.9+ for the traffic smoke check. No other dependencies.

## Run

    bash scripts/build.sh
    bash scripts/run.sh --port 8080

    curl -sS http://127.0.0.1:8080/metrics
    curl -sS 'http://127.0.0.1:8080/work?iterations=500000'

Options: `--port N` (0 picks a free port), `--interval-ms N` (100..60000),
`--interface NAME` (`auto` selects the first active non-loopback interface),
`--bind ADDRESS` (default `127.0.0.1`; use `0.0.0.0` only when the port must be
reachable from outside the machine, as in a container), `--alert METRIC>THRESHOLD`
(repeatable, default `process.cpu.percent>80`), `--variant COMPONENT=NAME`.
Benchmark-only options are listed under [Benchmark](#benchmark).

## Variants

| Component | Owner | Pattern (default) | Antipattern |
|---|---|---|---|
| `event-distribution` | Andronic Dragos Sebastian | `observer` | `polling` |

    bash scripts/run.sh --variant event-distribution=polling --poll-interval-ms 0

- `observer` (`distribution/ObserverDistributor`): `MetricService` publishes each sample and
  the distributor calls every subscriber synchronously, in order, isolating subscriber
  failures. No extra threads, no work while there is nothing to deliver.
- `polling` (`distribution/BusyPollingDistributor`): the publisher only overwrites a
  shared "latest sample" slot; each subscriber gets its own thread that checks the slot in
  a loop (`--poll-interval-ms 0` busy-spins, `N` parks N ms between checks). It burns a
  core per subscriber while idle, and a slow subscriber silently skips samples (counted as
  `missed`), which can hide alerts.

Both are behind `distribution/EventDistributor`; the server, history and alert monitor
do not know which one runs. `/metadata` reports the selected variants.

**Adding your component (teammates):** register it in `config/Options.VARIANTS`
(first option is the pattern/default), read the choice with `options.variant("your-component")`
in `Main`, and expose extra endpoints instead of editing the dispatcher:
`MonitorServer.addRoute(path, contentType, body)` for a plain GET endpoint at one exact path, or
`MonitorServer.addHandler(prefix, httpHandler)` for a whole subtree (`/prefix` and `/prefix/...`)
that needs other methods, query strings or its own status codes. Handlers run before the
GET-only rule. `/dashboard` is reserved for a handler: the browser dashboard (PR #7) should
register `"dashboard", List.of("mvc", "god")` in `Options.VARIANTS`, be selected with
`--variant dashboard=mvc|god`, and mount itself with `addHandler("/dashboard", ...)`. Add your variants to `bench/BenchmarkRunner.VARIANTS`
and metrics to its report if you want them in the benchmark tables.

## Test

    bash scripts/test.sh        # Java tests
    python3 traffic/demo.py     # bounded smoke check: starts the server, drives work, stops it

The smoke check starts its own server on a free port, waits for readiness, exercises
`/work`, verifies the readings and history, and always stops the process it started.
It is a smoke test, not a benchmark. Server output goes to `build/traffic-server.log`.

## Endpoints

| GET | Returns |
|---|---|
| `/health` | 503 until the first sample, then 200 |
| `/metadata` | Source, unit and meaning of each metric |
| `/metrics` | Latest sample |
| `/history` | Last 60 samples |
| `/work?iterations=N` | Burns CPU so you can watch the numbers move |
| `/alerts` | Alert count and the last 100 alerts (rule crossed upward; re-arms at or below the threshold) |
| `/bench/reset`, `/bench/report` | Benchmark mode only: start a measurement window / `key=value` report |

Unavailable readings are `null` with a reason, never a fake zero. Rate and delta
metrics are unavailable on the first sample, by design.

## Benchmark

`--benchmark` enables measurement support in the server: intervals down to 1 ms, a
`bench.spike` gauge with a `bench.spike>0` alert, and `/bench/*`. Extra options:
`--synthetic-metrics N` (payload gauges), `--spike-every-ms N` (inject a spike pulse; alert
latency = alert time - injection time), `--extra-subscribers N` (no-op subscribers),
`--poll-interval-ms N` (polling variant), `--collectors synthetic` (run only the synthetic
collector, so sampling cost does not cap the rate; on macOS the network collector spawns
`netstat` every sample, which limits real sampling to roughly 40-90 samples/s).

    bash scripts/bench.sh                     # quick preset: 3 runs, 2 s warm-up, 5 s window
    bash scripts/bench.sh --preset full       # final: 10 runs, 10 s warm-up, 30 s window
    bash scripts/bench.sh --scenario idle --runs 5

`bench/BenchmarkRunner` starts a fresh child JVM per run with the same flags
(`-Xms32m -Xmx64m`), interleaves variants round-robin, measures process CPU from outside
(`ProcessHandle`, or `ps` on macOS) over the window, and reads the in-process report
(delivery latency, missed samples, alert p50/p95/p99, missed alerts, allocations, GC, heap,
threads). It writes `build/bench/results-<preset>.csv` and `summary-<preset>.md` with
median [IQR] per scenario and variant and a two-sided Mann-Whitney U test (alpha 0.05) of
the pattern against each alternative. Two metrics are **primary** (pre-registered): process
CPU and alert latency p99. Their p-values are Holm-adjusted as one family across scenarios
and contrasts; all other metrics are exploratory, with raw p-values. Alert latency includes
the wait for the next sample; delivery latency (publish to subscriber) isolates the
distribution cost. The summary notes when CPU came from `ps` (10 ms steps on macOS) instead
of `ProcessHandle`. `--from-csv FILE` re-renders a summary from saved raw results without
running anything.

| Scenario | Sampling | Load | Spikes |
|---|---|---|---|
| idle | 1000 ms | none | none (CPU only; no alert latency) |
| nominal | 100 ms | none | every 300 ms |
| high-frequency | 5 ms | synthetic collector only, 100 metrics | every 20 ms |
| burst | 1 ms | synthetic collector only, 200 metrics, 4 extra subscribers | every 4 ms |

Variants compared: `observer`, `polling-spin` (poll interval 0), `polling-sleep-5ms`.
M2 preliminary results: [docs/benchmarks/m2-preliminary-test.md](docs/benchmarks/m2-preliminary-test.md).

## Metrics

19 metrics, all defined in `/metadata`.

| Metrics | Scope | Source | Caveat |
|---|---|---|---|
| `host.cpu.percent`, `process.cpu.percent` | host, process | `OperatingSystemMXBean` | Host load includes other processes; process CPU is a delta over wall time |
| `host.ram.total.bytes`, `host.ram.used.bytes` | host | `OperatingSystemMXBean` | Used RAM includes OS caches |
| `jvm.heap.{used,committed,max}.bytes`, `jvm.nonheap.used.bytes` | process | `MemoryMXBean` | Heap use is not process RSS |
| `jvm.gc.collections.total`, `jvm.gc.collection.time.ms.total` | process | `GarbageCollectorMXBean` | Accumulated totals, not a pause distribution or p99 |
| `jvm.threads.{live,daemon,peak,started.total}` | process | `ThreadMXBean` | Platform threads only; counters are read independently, so a sample is not atomic |
| `jvm.uptime.ms` | process | `RuntimeMXBean` | Time since JVM start, not host uptime; resets when the JVM restarts |
| `host.network.{rx,tx}.bytes.total`, `host.network.{rx,tx}.bytes.per.second` | host/interface | `/proc/net/dev` or `netstat -ibn` | Whole-interface counters, including other processes |

## Docker

Both images run this same demo and reuse `scripts/build.sh` and `scripts/run.sh`.
Both use build context **the repository root** and bind `0.0.0.0` inside the container
so the published port is reachable. Publish it on `127.0.0.1` as below: the server has
no authentication, so `-p 8080:8080` would expose it to the whole network.

`Dockerfile` - main project deployment. Multi-stage JDK build, JRE runtime with only
the jar.

    docker build -t sasps-monitor .
    docker run --rm -p 127.0.0.1:8080:8080 sasps-monitor
    curl -sS http://127.0.0.1:8080/health

`demo/Dockerfile` - demo-specific deployment. Adds Python and `traffic/`, so the
smoke check and the Java tests also run inside the container.

    docker build -f demo/Dockerfile -t sasps-monitor-demo .
    docker run --rm -p 127.0.0.1:8080:8080 sasps-monitor-demo
    docker run --rm sasps-monitor-demo python3 traffic/demo.py
    docker run --rm sasps-monitor-demo bash scripts/test.sh

In a container, `host.*` metrics describe the container's view of the machine, not the
Docker host: the network interface is the container's namespaced `eth0`, and CPU and
RAM reflect whatever the JVM sees under the container's limits. Process and JVM metrics
are unaffected.

## Layout

    src/main/java/sasps/
      contracts/          Metric, Reading, Sample, MetricCollector
      metrics/            The six collectors defining the 19 metrics
      monitoring/demo/    MetricService (sampling), SampleHistory (bounded)
      distribution/       EventDistributor: ObserverDistributor (pattern), BusyPollingDistributor (antipattern)
      alerts/             AlertRule, AlertMonitor (threshold alerts as a subscriber)
      config/             Options (CLI parsing, variant registry)
      bench/              SyntheticCollector, BenchProbe (/bench endpoints), BenchmarkRunner (harness)
      stats/              Percentiles, IQR, Mann-Whitney U
      server/             MonitorServer (endpoints, addRoute/addHandler, workload), Json (responses)
      Main.java           Startup wiring
    src/test/java/sasps/  TestSuite entry point plus one test class per package
    traffic/              Bounded traffic generator and smoke checks
    scripts/              build.sh, run.sh, test.sh, bench.sh
    docs/benchmarks/      Committed benchmark summaries
