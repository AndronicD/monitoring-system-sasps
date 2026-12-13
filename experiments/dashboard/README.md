# Browser dashboard: MVC vs God Controller – experiments (M2)

Component: Browser Dashboard (owner: Ciornei Alexandru-Ștefan). This folder contains the benchmark
(`bench.py`, `LoadGen.java`), the methodology and the M2 preliminary results. Raw outputs, tables
and charts are generated into `results/` (git-ignored) by `bench.py`.

    python3 -m venv .venv && .venv/bin/pip install -r experiments/dashboard/requirements.txt
    .venv/bin/python -m playwright install chromium
    .venv/bin/python experiments/dashboard/bench.py all          # ~1 hour; JDK 17+ via JAVA_HOME or PATH
    .venv/bin/python experiments/dashboard/bench.py all --quick  # smoke run of the harness
    .venv/bin/python experiments/dashboard/bench.py server|client|static|jit|analyze --help

## 1. Hypotheses

M1: *a dashboard with separated components (MVC) performs better and is easier to change than the
same dashboard with a God Controller.* Split into three questions, each answered by comparing the
two variants on the same measurements:

| ID | Question | Measured as |
|---|---|---|
| H1 | Server: does MVC respond as fast and use as few resources? | latency p50/p99, throughput, update and read-after-write latency, CPU and allocation per request, GC |
| H2 | Browser: does one update cost less with MVC? | main-thread time, layouts, style recalculations, DOM mutations, JS heap, typing while polling |
| H3 | Is MVC code smaller, simpler and less coupled? | lizard (NLOC, cyclomatic complexity, function length, duplication), CK (CBO, WMC, RFC, LCOM) |

H3 is a single snapshot per variant in M2; the change-effort experiment is planned for M3.

## 2. The two variants (the single factor)

One jar, `--variant dashboard=mvc|god` (registered in `Options.VARIANTS`). Everything else is shared:
collectors, sampler, event distributor, history, existing endpoints, JVM flags, page, CSS, Chart.js
and formatting helpers.

| | MVC | God Controller |
|---|---|---|
| Server (Java) | `DashboardModel` (thresholds, status rules), `DashboardView` (JSON, static files), `DashboardController` (HTTP → model → view) | `GodDashboardController`: routing, validation, state, rules, JSON and static files in one class; `handle()` is 259 lines |
| Browser (JS) | `model.js` (state + change events, API gateway), `view.js` (5 views, each patches only what changed), `controller.js` (intents, polling) | `god/controller.js`: one module that owns all state, fetches, filters, builds the page once and updates it in place by selector |

Fairness rules: same features, algorithms, validation order and error messages; the JSON API is
**byte-identical** (`DashboardTests` runs one contract against both and compares full transcripts).
Implementation techniques that are not the pattern itself are the same in both variants, so they cannot
explain a difference:

- Server: both keep thresholds in a `volatile` immutable map replaced on each write (status reads need no
  lock or copy) and build JSON with a single `StringBuilder` per response.
- Browser: both build the page once and update it in place, update existing Chart.js charts, skip polls
  without a new sample, and leave the threshold form alone while polling.

What remains is the structure, which is what is measured:

- Server: three small classes with one responsibility each vs one class whose `handle()` contains
  every path (2,822 bytes of bytecode vs at most 326 per MVC method).
- Browser: MVC views receive change events from the model and touch only the nodes whose data
  changed. The God module has no model and no notion of "what changed", so on each new sample it looks
  up every card by selector and rewrites all of its fields.

An earlier version of the God client rebuilt the whole page with `innerHTML` on every update. Review of
PR #7 pointed out that this mixes a second factor (full re-render vs patching) into the comparison, so it
was rewritten as above; the M2 results below use the in-place God client.

## 3. Protocol and instruments

- Same machine, JDK 17, `-Xms32m -Xmx64m` (as `scripts/run.sh`); environment saved in `results/*/environment.json`.
- Fresh JVM (and fresh browser context) per run; warm-up, then a fixed window; **10 runs** per variant
  and scenario; variant order alternates between runs so machine drift affects both.
- Measured from outside the application; the app contains no measurement code.

**Server** (`bench.py server`, `LoadGen.java`): a closed-loop Java load generator repeats what the
browser does per poll (`GET /dashboard/api/status`, then `GET /history?since=`). 5 s warm-up, 10 s window.
Scenarios follow the M1 load profiles; for the dashboard the load factor is the request rate, not the
sampling interval (the sampling-interval profiles belong to the event-distribution benchmark):

| Scenario | M1 profile | Clients | Pacing |
|---|---|---|---|
| idle | idle (repaus) | 1 | 1 poll/s |
| nominal | nominal | 10 | 1 poll/s each |
| saturation | high frequency (frecvență înaltă) | 50 | no think time |
| burst | burst | 100 | all clients together every 5 s |
| write-mix | added for M2: threshold updates | 10 | 100 ms think time, 10 % threshold writes; each client owns one metric |

Latency per request (µs) from the load generator; **update latency** = `PUT` response time,
**read-after-write** = `PUT` start → first status reflecting it; server CPU from `ps`/`/proc` at
window edges (10 ms resolution); allocation (`jdk.ThreadAllocationStatistics`, 1 s period)
and GC (`jdk.GarbageCollection`) from JFR. Idle and nominal use so little CPU per window (about
0.1 and 0.3 s, i.e. 10–30 clock steps) that CPU per request is reported as **not measurable** there.

**Browser** (`bench.py client`): headless Chromium via Playwright, 1440×900, `/dashboard?poll=250`,
server sampling at the same 250 ms so every poll brings new data. Scenarios: `default-charts`
(4 charts) and `all-charts` (19 charts). 3 s warm-up, 15 s window. An injected script counts updates
(new sample sequences in the app's own status responses), DOM mutation records and inserted elements
(`MutationObserver`, whole subtrees) and long tasks; Chrome DevTools Protocol gives main-thread task
time, script time, layout and style-recalculation counts, and JS heap after a forced GC. A typing probe
then types `123456789` into the threshold field at 125 ms per key and records focus and kept keystrokes.

**Static** (`bench.py static`): lizard on each variant's Java and JS; CK 0.7.0 on the Java (it does not
parse records). Shared code is excluded.

**JIT diagnostic** (`bench.py jit`): JFR `jdk.Compilation` and `jdk.Deoptimization` for `sasps.dashboard.*`
under nominal and write-mix load (3 runs, 15 s from JVM start). It explains a server result.

**Comparison** (`bench.py analyze`): the unit is the run (each run gives one value per metric, e.g. its
p99). For each metric: median over the 10 runs, IQR (spread of the middle 50 % of runs), the
difference of medians in %, and the two-sided **Mann-Whitney U test** planned in M1 (U and p; exact
distribution when there are no ties, tie-corrected normal approximation otherwise). A variant counts as
**better** only if p < 0.05 **and**, as an effect-size filter, its median is better by at least 1 % and
the two IQR ranges do not overlap; otherwise the variants are reported as **similar**. With 10 runs per
variant the smallest possible exact p is about 1·10⁻⁵ (all runs of one variant better than all runs of
the other). The rule was fixed before the final runs.

## 4. Results (13 Dec 2026; Apple M3 Max, macOS, Zulu JDK 17.0.19, Chromium 160 headless)

Overall, over 52 measured comparisons (32 server, 20 browser): **MVC better in 21, similar in 29, God
better in 2** (both are "script time" in the browser, explained below). Values are medians over 10 runs.

### H1 – server: same speed, MVC uses fewer resources

| Scenario | Metric | MVC | God | God vs MVC | Verdict |
|---|---|---|---|---|---|
| all 5 | status / history latency p50 and p99 | – | – | −13 … +11 % | similar |
| saturation | throughput | 33,506 req/s | 34,506 req/s | +3.0 % | similar |
| write-mix | update (PUT) p99 / read-after-write p99 | 5.23 / 7.37 ms | 4.32 / 6.62 ms | −17 / −10 % | similar |
| idle | allocated per request | 73,792 B | 79,494 B | +7.7 % | **MVC better** |
| nominal | allocated per request | 46,497 B | 52,082 B | +12.0 % | **MVC better** |
| saturation | allocated per request | 34,868 B | 40,233 B | +15.4 % | **MVC better** |
| write-mix | allocated per request | 36,837 B | 43,118 B | +17.1 % | **MVC better** |
| write-mix | server CPU per request | 0.448 ms | 0.613 ms | +36.8 % | **MVC better** |
| idle / nominal / saturation / burst | server CPU per request | 5.75 / 1.50 / 0.036 / 1.37 ms | 5.75 / 1.65 / 0.036 / 1.35 ms | 0 … +10 % | similar |
| saturation | GC collections / pause per window | 1,264 / 619 ms | 1,192 / 586 ms | −6 / −5 % | similar |

JIT diagnostic (3 runs):

| | MVC | God |
|---|---|---|
| nominal: compilations / compile time / largest compiled method | 22–24 / 15–21 ms / 18 KB | 1 / 17–19 ms / 159 KB |
| write-mix: compilations / compile time / largest compiled method | 35–36 / 204–245 ms / 41 KB | 4–5 / **487–593 ms** / **190 KB**, 1–2 OSR |

Interpretation:

- **Response time and throughput do not depend on the structure.** Both run the same algorithm, the JIT
  compiles both, and the JDK HTTP stack dominates response time; all latency and throughput comparisons
  are within run-to-run spread.
- **MVC allocates 8–17 % less per request.** The model owns its thresholds and keeps them as an
  immutable map replaced on each write, so a status request reads it without a lock or a copy. The God
  Controller keeps the same state as two parallel maps touched inline by several branches and copies both
  on every request. Encapsulating state is what makes the cheaper approach a local change.
- **MVC uses 27 % less CPU when reads and writes mix.** The God `handle()` is 2,822 bytes of bytecode
  (largest MVC method: 326); under write-mix HotSpot recompiles it into one ~190 KB method several times
  (with OSR), spending 2–3× more compile time than MVC's small methods. With read-only load the method
  is compiled once and CPU is the same.
- **GC is similar.** G1 sizes the heap adaptively; in an earlier run God got a 4 MB larger heap and so
  fewer collections (checked with `-Xlog:gc+heap`); pause per collection is the same in both.

### H2 – browser: MVC is clearly cheaper and behaves correctly

| Per update with a new sample | MVC (4 / 19 charts) | God (4 / 19 charts) | God vs MVC | Verdict |
|---|---|---|---|---|
| main-thread task time | 6.2 / 12.3 ms | 12.0 / 23.7 ms | **+92 % / +93 %** | MVC better |
| layouts | 1 / 1 | 12 / 57 | ×12 / ×57 | MVC better |
| style recalculations | 2.1 / 2.9 | 12 / 57 | ×6 / ×20 | MVC better |
| DOM mutation records | 7.9 / 10.4 | 57 / 267 | ×7 / ×26 | MVC better |
| DOM nodes inserted | 7.9 / 10.4 | 306 / 396 | ×39 / ×38 | MVC better |
| JS heap after GC | 3.47 / 6.12 MiB | 3.60 / 6.35 MiB | +4 % / +4 % | MVC better |
| keystrokes kept while typing a threshold | 100 % / 100 % | 11 % / 17 % | −89 % / −83 % | MVC better |
| threshold input keeps focus | 10 of 10 runs | 0 of 10 runs | | MVC better |
| script time | 4.1 / 9.2 ms | 0.6 / 0.7 ms | −85 % / −92 % | God better |
| long tasks (> 50 ms) | 0 | 0 | | similar |

Interpretation:

- **Separation enables targeted updates.** MVC views get change events from the model and write only the
  text and status classes that actually changed, plus new points into the existing charts: about 8–10 DOM
  mutations and one layout per update. The God Controller has no notion of "what changed": it rebuilds
  the page and re-creates every chart, so its cost grows with the page (57 forced layouts per update
  with 19 charts, one per new canvas). Total main-thread time per update is about half with MVC.
- **Script time is the one God "win", and it is misleading.** God runs little JavaScript because the work
  moves into HTML parsing, layout and style recalculation, which is not script time. MVC's script time is
  mostly Chart.js redrawing existing charts. Main-thread task time includes everything and is the measure
  that matters.
- **The anti-pattern causes a functional defect, not only a slowdown.** Re-rendering destroys the input
  being edited: with the usual work-around the text survives but focus does not, so only the first
  keystroke lands. Fixing it inside the God Controller means more special cases in the same function.

### H3 – maintainability: same logic, concentrated vs distributed

| | Java MVC | Java God | JS MVC | JS God |
|---|---|---|---|---|
| files / types | 3 / 9 | 1 / 1 | 3 / 7 | 1 / 0 |
| NLOC | 453 | 321 | 486 | 236 |
| functions | 29 | 3 | 99 | 32 |
| total cyclomatic complexity | 88 | 87 | 173 | 90 |
| **max CCN of one function** | 8 | **80** | 10 | **29** |
| **longest function (NLOC)** | 30 | **259** | 38 | **76** |
| functions with CCN > 10 | 0 | 1 | 0 | 1 |
| CK: max WMC / RFC of a class | 33 / 54 | 87 / 70 | | |

Total complexity of the Java code is the same (88 vs 87), because both implement the same logic. MVC
spreads it so that no function exceeds CCN 8–10; the God Controller concentrates it in one function with
CCN 80, far above the usual limit of 10–15 for code that can be tested and changed safely. MVC needs more
code (+41 % Java, about ×2 JS NLOC: interfaces between layers, wiring, value types). Whether that pays off
when features are added is the M3 change-effort experiment.

### Answer to the M1 hypothesis

MVC is better overall, by different amounts in different areas:

- **Browser: clearly better.** About half the main-thread time per update, 12–57× fewer layouts, and
  correct input handling while the page refreshes.
- **Server resources: somewhat better.** 8–17 % less memory allocated per request in every steady
  scenario and 27 % less CPU when reads and writes mix.
- **Server response time and throughput: similar.** Using MVC on the server costs nothing in speed.
- **Code structure: better distributed.** The same total complexity, but no function above CCN 8–10,
  instead of one function with CCN 80. MVC needs more lines of code.

## 5. Limitations

- One laptop, not isolated; load generator and server share the machine.
- Idle/nominal CPU per request is coarse (10 ms `ps` resolution, ~20 requests per idle window).
- JFR allocation counters are sampled each second, so window edges are approximate (same for both).
- Headless Chromium has no GPU compositing; absolute browser times differ from a desktop browser.
- One implementation per variant, by one author; static metrics are one snapshot; CK ignores records.
- The JIT explanation is from one JDK (17) on one OS.

## 6. Problems met and changes to the plan

Problems (all fixed before the final runs):

- The development machine defaults to Java 8; scripts use `JAVA_HOME` (JDK 17).
- Concurrent threshold writes overwrote each other, so read-after-write never completed; each virtual
  client now owns one metric.
- JFR writes startup lines to stdout, so the runner now looks for the server's `LISTENING` line among them.
- `MutationObserver` reports only the top-level nodes of an `innerHTML` replacement; the harness counts
  whole inserted subtrees.
- Polling faster than sampling made MVC skip most updates and inflated the difference; the server now
  samples at the poll interval and both clients skip unchanged polls.
- JS heap read without GC was bimodal; the harness now forces a GC before reading it.
- App-side measurement hooks were removed in favour of external measurement (CDP, injected observers),
  so the application contains no benchmark code.
- A review of the first MVC implementation found inefficiencies unrelated to the pattern: JSON built
  with streams and string concatenation, a regex split and `Set` per request to check the HTTP method,
  and the threshold map copied under a lock on every read. They were fixed (single `StringBuilder`,
  constant method sets, immutable copy-on-write state) before the final runs. The JSON output did not
  change (contract tests).
- Review of PR #7 found that the comparison still mixed in factors other than the pattern: the MVC model
  had the copy-on-write state but the God server did not (it explained most of the earlier "8–17 % less
  allocation" result), and the God browser client rebuilt the whole page while MVC patched it. Both God
  variants now use the same techniques (§2) and all experiments were re-run.
- PR #8 (event distribution) merged first and introduced the shared variant registry, `EventDistributor`
  and `MonitorServer.addHandler`; the dashboard now registers as `--variant dashboard=mvc|god`, mounts
  on `/dashboard` with `addHandler`, and the experiments were re-run on that base.

Changes compared with M1:

- Comparison per metric with the M1 Mann-Whitney U test (U and p) plus a fixed effect-size filter
  (≥ 1 % difference of medians, non-overlapping IQRs); no multiple-comparison correction, so with about
  50 comparisons a few "better" verdicts could be chance at α = 0.05.
- Load scenarios mapped to the M1 profiles (§3); write-mix was added for threshold updates.
- Added browser-side measurements (main-thread time, layouts, DOM, typing) and the JIT diagnostic.
- "Files/lines changed per new feature" moves to M3, because it needs features added to both variants.
- The dashboard reuses and extends the existing API (`/history?since&limit`); only dashboard logic
  (status, thresholds) got new endpoints.
- Dashboard thresholds are display rules, separate from the alert rules of the event-distribution
  component (`--alert`); their `process.cpu.percent` defaults agree (CRIT at 80 %, the alert threshold).
  Showing alerts on the dashboard is an M3 integration step.

## 7. Plan until M3

1. Change-effort experiment: the same four features on both variants (CSV export of history, alert-log
   panel of status transitions, rate-of-change threshold rule, new metric with its own formatter);
   measure files/functions touched, lines changed, change scattering, CCN growth, test changes.
2. Robustness: second machine or Linux container, JDK 21 for the JIT result, fixed young generation
   (`-Xmn`) so GC counts compare like for like, a long session for memory growth, and an ablation that
   splits the God `handle()` into private methods without changing its responsibilities (method size vs
   God Controller).
3. Integration: alerts from the Observer/Notifier component on the dashboard; collectors from the
   Abstract Factory shown without dashboard changes.
4. Final run of all scenarios and the comparative report.
