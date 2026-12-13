#!/usr/bin/env python3
"""Dashboard experiments: MVC vs God Controller (server, browser, static code, JIT).

    .venv/bin/python experiments/dashboard/bench.py all            # everything, about one hour
    .venv/bin/python experiments/dashboard/bench.py all --quick    # smoke run of the harness only
    .venv/bin/python experiments/dashboard/bench.py server|client|static|jit|analyze [options]

Needs JDK 17+ (JAVA_HOME or java on PATH) and the packages in requirements.txt. Outputs go to
results/ next to this file (git-ignored; regenerate them with this script). See README.md.
"""
import argparse
import csv
import gzip
import json
import os
import platform
import queue
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
RESULTS = HERE / "results"
JAR = ROOT / "build/resource-monitor.jar"
VARIANTS = ("mvc", "god")
# Same heap flags as scripts/run.sh, so experiments run the application as deployed.
JVM_FLAGS = ["-Xms32m", "-Xmx64m", "--add-modules", "jdk.httpserver"]

# JFR settings: only the events each experiment reads; events not listed are off.
JFC = {
    "measure": {"jdk.ThreadAllocationStatistics": {"enabled": "true", "period": "1 s"},
                "jdk.GarbageCollection": {"enabled": "true", "threshold": "0 ms"}},
    "jit": {"jdk.Compilation": {"enabled": "true", "threshold": "0 ms"},
            "jdk.Deoptimization": {"enabled": "true", "stackTrace": "false"}},
}

SERVER_SCENARIOS = {
    "idle": {"clients": 1, "think-ms": 1000},
    "nominal": {"clients": 10, "think-ms": 1000},
    "saturation": {"clients": 50, "think-ms": 0},
    "burst": {"clients": 100, "burst-period-ms": 5000},
    "write-mix": {"clients": 10, "think-ms": 100, "write-ratio": 0.1},
}
CLIENT_SCENARIOS = ("default-charts", "all-charts")


# --------------------------------------------------------------------------------------------
# Shared helpers: JDK, server lifecycle, process statistics, files
# --------------------------------------------------------------------------------------------

def java_bin():
    home = os.environ.get("JAVA_HOME")
    java = str(Path(home) / "bin/java") if home else "java"
    output = subprocess.run([java, "-version"], capture_output=True, text=True).stderr
    match = re.search(r'version "(\d+)', output)
    if not match or int(match.group(1)) < 17:
        raise SystemExit(f"JDK 17+ required (found: {output.splitlines()[0] if output else 'none'}); set JAVA_HOME")
    return Path(java).parent


def tool(name):
    return str(java_bin() / name)


def build_jar():
    env = dict(os.environ, PATH=f"{java_bin()}{os.pathsep}{os.environ['PATH']}")
    subprocess.run(["bash", "scripts/build.sh"], cwd=ROOT, check=True, env=env, stdout=subprocess.DEVNULL)


def write_jfc(directory, kind):
    events = "".join(
        f'  <event name="{name}">' + "".join(f'<setting name="{k}">{v}</setting>' for k, v in settings.items())
        + "</event>\n" for name, settings in JFC[kind].items())
    path = Path(directory) / f"{kind}.jfc"
    path.write_text(f'<?xml version="1.0" encoding="UTF-8"?>\n<configuration version="2.0" label="{kind}">\n'
                    f"{events}</configuration>\n")
    return path


def compile_loadgen(directory):
    classes = Path(directory) / "loadgen"
    subprocess.run([tool("javac"), "--release", "17", "-d", str(classes), str(HERE / "LoadGen.java")], check=True)
    return classes


def http_get(url, timeout=5):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return response.status, response.read()


class Server:
    """Starts the monitor with one dashboard variant on a free port and stops it reliably."""

    def __init__(self, variant, jvm_flags=(), app_args=(), log_path=None):
        log_path = log_path or RESULTS / "server.log"
        log_path.parent.mkdir(parents=True, exist_ok=True)
        self.log = open(log_path, "a")
        command = [tool("java"), *JVM_FLAGS, *jvm_flags, "-jar", str(JAR), "--port", "0",
                   "--variant", f"dashboard={variant}", *app_args]
        self.process = subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=self.log, text=True)
        lines = queue.Queue()
        threading.Thread(target=lambda: [lines.put(line) for line in self.process.stdout], daemon=True).start()
        deadline = time.monotonic() + 15
        match = None
        while match is None:
            try:
                line = lines.get(timeout=max(0.1, deadline - time.monotonic()))
            except queue.Empty as error:
                self.stop()
                raise RuntimeError(f"Server did not start; see {log_path}") from error
            # JFR prints its own startup lines to stdout before the server's LISTENING line.
            match = re.search(r"LISTENING http://\S+?:(\d+)", line)
            if match is None and line.startswith("[") and "error" in line:
                self.stop()
                raise RuntimeError(f"Server failed to start: {line.strip()}")
        self.base = f"http://127.0.0.1:{match.group(1)}"
        self.pid = self.process.pid
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            try:
                if http_get(self.base + "/health")[0] == 200:
                    return
            except (urllib.error.URLError, ConnectionError):
                pass
            time.sleep(0.1)
        self.stop()
        raise RuntimeError("Server never became ready")

    def stop(self):
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=5)
        self.log.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.stop()


def cpu_seconds(pid):
    """User+system CPU time of a process; /proc on Linux, ps (centisecond resolution) on macOS."""
    if platform.system() == "Linux":
        fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
        return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")
    text = subprocess.run(["ps", "-o", "time=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()
    days, _, clock = text.rpartition("-")
    seconds = 0.0
    for part in clock.split(":"):
        seconds = seconds * 60 + float(part)
    return seconds + (int(days) * 86400 if days else 0)


def rss_kib(pid):
    text = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()
    return int(text) if text else None


def environment(**extra):
    java = subprocess.run([tool("java"), "-version"], capture_output=True, text=True).stderr.splitlines()
    cpu = platform.processor()
    if platform.system() == "Darwin":
        cpu = subprocess.run(["sysctl", "-n", "machdep.cpu.brand_string"], capture_output=True, text=True).stdout.strip()
    return {"os": f"{platform.system()} {platform.release()}", "cpu": cpu, "logicalCpus": os.cpu_count(),
            "java": java[1] if len(java) > 1 else java[0], "jvmFlags": JVM_FLAGS,
            "date": time.strftime("%Y-%m-%dT%H:%M:%S%z"), **extra}


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n")


def write_csv(path, rows, fields=None, append=False):
    if not rows:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    new = not (append and path.exists())
    with open(path, "a" if append else "w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields or list(rows[0]))
        if new:
            writer.writeheader()
        writer.writerows(rows)


def read_csv(path):
    if not path.exists():
        return []
    with open(path) as handle:
        return list(csv.DictReader(handle))


def parse_time(text):
    """Epoch ms of a JFR timestamp. JFR prints nanoseconds; Python < 3.11 accepts at most 6 fraction digits."""
    text = re.sub(r"(\.\d{6})\d+", r"\1", text)
    return datetime.fromisoformat(text).timestamp() * 1000


def iso_seconds(text):
    match = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?", text or "")
    if not match:
        return 0.0
    hours, minutes, seconds = match.groups()
    return int(hours or 0) * 3600 + int(minutes or 0) * 60 + float(seconds or 0)


def jfr_events(jfr_file, events):
    output = subprocess.run([tool("jfr"), "print", "--json", "--events", ",".join(events), str(jfr_file)],
                            capture_output=True, text=True, check=True).stdout
    return json.loads(output)["recording"]["events"]


def alternating(runs):
    """Variant order per run alternates (ABBA...) so slow machine drift affects both variants."""
    for run in range(1, runs + 1):
        yield run, VARIANTS if run % 2 else tuple(reversed(VARIANTS))


# --------------------------------------------------------------------------------------------
# Server experiment: latency, throughput and resource cost under five load scenarios
# --------------------------------------------------------------------------------------------

def jfr_window(jfr_file, start_ms, end_ms):
    """Allocation and GC inside [start, end]. Allocation counters are cumulative per thread and
    sampled every second, so window edges are accurate to about one period."""
    before, last = {}, {}
    gc_count, gc_pause = 0, 0.0
    for event in jfr_events(jfr_file, ["jdk.ThreadAllocationStatistics", "jdk.GarbageCollection"]):
        values = event["values"]
        at = parse_time(values["startTime"])
        if event["type"] == "jdk.GarbageCollection":
            if start_ms <= at <= end_ms:
                gc_count += 1
                gc_pause += iso_seconds(values.get("sumOfPauses"))
            continue
        thread = values.get("thread") or {}
        key = thread.get("javaThreadId") or thread.get("osThreadId")
        if at <= start_ms:
            before[key] = max(before.get(key, 0), values["allocated"])
        if at <= end_ms:
            last[key] = max(last.get(key, 0), values["allocated"])
    return sum(v - before.get(k, 0) for k, v in last.items()), gc_count, gc_pause * 1000


def latency_rows(raw_file, variant, scenario, run, window_s):
    by_endpoint = defaultdict(list)
    with open(raw_file) as handle:
        for row in csv.DictReader(handle):
            by_endpoint[row["endpoint"]].append(row)
    rows = []
    for endpoint, items in sorted(by_endpoint.items()):
        ms = np.array([int(r["latency_us"]) for r in items]) / 1000.0
        rows.append({
            "variant": variant, "scenario": scenario, "run": run, "endpoint": endpoint, "requests": len(items),
            "throughput_rps": round(len(items) / window_s, 2),
            **{f"p{q}_ms": round(float(np.percentile(ms, q)), 4) for q in (50, 95, 99)},
            "max_ms": round(float(ms.max()), 4), "mean_ms": round(float(ms.mean()), 4),
            "errors": sum(1 for r in items if not 200 <= int(r["status"]) < 300),
            "mean_bytes": round(float(np.mean([int(r["bytes"]) for r in items])), 1),
        })
    return rows


def server_run(work, classes, jfc, variant, scenario, run, args, out):
    jfr_file, raw_file = work / f"{variant}-{scenario}-{run}.jfr", work / f"{variant}-{scenario}-{run}.csv"
    flags = [f"-XX:StartFlightRecording=filename={jfr_file},settings={jfc},dumponexit=true"]
    with Server(variant, flags, log_path=out / "server.log") as server:
        full_history_bytes = len(http_get(server.base + "/history")[1])
        command = [tool("java"), "-cp", str(classes), "LoadGen", "--base", server.base, "--warmup-s",
                   str(args.warmup), "--duration-s", str(args.duration), "--out", str(raw_file)]
        for key, value in SERVER_SCENARIOS[scenario].items():
            command += [f"--{key}", str(value)]
        loadgen = subprocess.Popen(command, stdout=subprocess.PIPE, text=True)
        cpu_start = cpu_end = summary = None
        for line in loadgen.stdout:
            if line.startswith("MEASURE_START"):
                cpu_start = cpu_seconds(server.pid)
            elif line.startswith("MEASURE_END"):
                cpu_end = cpu_seconds(server.pid)
            elif line.startswith("SUMMARY"):
                summary = json.loads(line.split(" ", 1)[1])
        if loadgen.wait() != 0 or summary is None:
            raise RuntimeError(f"Load generator failed for {variant}/{scenario}/run {run}")
        rss = rss_kib(server.pid)
    window_s = (summary["windowEndMs"] - summary["windowStartMs"]) / 1000
    allocated, gc_count, gc_pause_ms = jfr_window(jfr_file, summary["windowStartMs"], summary["windowEndMs"])
    requests = max(summary["requests"], 1)
    cpu_ms = (cpu_end - cpu_start) * 1000
    resources = {
        "variant": variant, "scenario": scenario, "run": run, "requests": summary["requests"],
        "errors": summary["errors"], "window_s": round(window_s, 3), "cpu_ms": round(cpu_ms, 1),
        "cpu_ms_per_req": round(cpu_ms / requests, 5), "alloc_bytes": allocated,
        "alloc_bytes_per_req": round(allocated / requests, 1), "gc_count": gc_count,
        "gc_pause_ms": round(gc_pause_ms, 3), "rss_kib": rss, "full_history_bytes": full_history_bytes,
    }
    latency = latency_rows(raw_file, variant, scenario, run, window_s)
    if args.keep_raw:
        (out / "raw").mkdir(exist_ok=True)
        with open(raw_file, "rb") as source, gzip.open(out / "raw" / f"{raw_file.name}.gz", "wb") as target:
            shutil.copyfileobj(source, target)
    raw_file.unlink()
    jfr_file.unlink()
    return latency, resources


def cmd_server(args):
    out = RESULTS / "server"
    out.mkdir(parents=True, exist_ok=True)
    for name in ("latency.csv", "resources.csv", "server.log"):
        (out / name).unlink(missing_ok=True)
    write_json(out / "environment.json", environment(runs=args.runs, durationS=args.duration, warmupS=args.warmup,
                                                     scenarios={s: SERVER_SCENARIOS[s] for s in args.scenarios}))
    total, done, started = args.runs * len(args.scenarios) * len(VARIANTS), 0, time.monotonic()
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        classes, jfc = compile_loadgen(work), write_jfc(work, "measure")
        for run, order in alternating(args.runs):
            for scenario in args.scenarios:
                for variant in order:
                    latency, resources = server_run(work, classes, jfc, variant, scenario, run, args, out)
                    write_csv(out / "latency.csv", latency, append=True)
                    write_csv(out / "resources.csv", [resources], append=True)
                    done += 1
                    print(f"[server {done}/{total}] run {run} {scenario:<10} {variant:<3} {resources['requests']:>7} req"
                          f"  cpu/req {resources['cpu_ms_per_req']:.4f} ms  alloc/req "
                          f"{resources['alloc_bytes_per_req']:.0f} B  ({time.monotonic() - started:.0f}s)", flush=True)


# --------------------------------------------------------------------------------------------
# JIT diagnostic: compilations and deoptimizations of the dashboard code (explains a server result)
# --------------------------------------------------------------------------------------------

def cmd_jit(args):
    out = RESULTS / "jit"
    out.mkdir(parents=True, exist_ok=True)
    (out / "server.log").unlink(missing_ok=True)
    rows = []
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        classes, jfc = compile_loadgen(work), write_jfc(work, "jit")
        for run, order in alternating(args.runs):
            for scenario in ("nominal", "write-mix"):
                for variant in order:
                    jfr_file = work / f"jit-{variant}-{scenario}-{run}.jfr"
                    flags = [f"-XX:StartFlightRecording=filename={jfr_file},settings={jfc},dumponexit=true"]
                    with Server(variant, flags, log_path=out / "server.log") as server:
                        command = [tool("java"), "-cp", str(classes), "LoadGen", "--base", server.base,
                                   "--warmup-s", "0", "--duration-s", str(args.duration), "--out", str(work / "raw.csv")]
                        for key, value in SERVER_SCENARIOS[scenario].items():
                            command += [f"--{key}", str(value)]
                        subprocess.run(command, check=True, stdout=subprocess.DEVNULL)
                    compilations, compile_s, max_code, osr, deopts = 0, 0.0, 0, 0, Counter()
                    for event in jfr_events(jfr_file, ["jdk.Compilation", "jdk.Deoptimization"]):
                        values = event["values"]
                        method = values.get("method")
                        if not method or not method["type"]["name"].startswith("sasps/dashboard"):
                            continue
                        if event["type"] == "jdk.Compilation":
                            compilations += 1
                            compile_s += iso_seconds(values.get("duration"))
                            max_code = max(max_code, values.get("codeSize") or 0)
                            osr += bool(values.get("isOsr"))
                        else:
                            name = f"{method['type']['name'].replace('/', '.')}::{method['name']}"
                            deopts[f"{name} {values.get('reason')}"] += 1
                    jfr_file.unlink()
                    rows.append({"variant": variant, "scenario": scenario, "run": run, "compilations": compilations,
                                 "compile_ms": round(compile_s * 1000, 2), "max_code_bytes": max_code,
                                 "osr_compilations": osr, "deoptimizations": sum(deopts.values()),
                                 "deopt_reasons": "; ".join(f"{k} x{v}" for k, v in deopts.most_common(4))})
                    r = rows[-1]
                    print(f"[jit] run {run} {scenario:<9} {variant:<3} compilations {r['compilations']:>3}  compile "
                          f"{r['compile_ms']:>7.1f} ms  max code {r['max_code_bytes']:>6} B  OSR {r['osr_compilations']}"
                          f"  deopts {r['deoptimizations']}", flush=True)
    write_csv(out / "jit.csv", rows)


# --------------------------------------------------------------------------------------------
# Browser experiment: cost of one dashboard update, measured from outside the page
# --------------------------------------------------------------------------------------------

PROBE = """
window.__probe = { records: 0, added: 0, longTasks: [], sequences: new Set() };
// Count updates that carry a new sample by watching the app's own status responses.
const nativeFetch = window.fetch.bind(window);
window.fetch = async (...args) => {
  const response = await nativeFetch(...args);
  if (String(args[0]).includes('/dashboard/api/status') && response.ok) {
    response.clone().json().then((body) => window.__probe.sequences.add(body.sequence)).catch(() => {});
  }
  return response;
};
// innerHTML replacements report only top-level nodes, so count each inserted subtree in full.
const subtreeSize = (node) => node.nodeType === 1 ? 1 + node.getElementsByTagName('*').length : 1;
new MutationObserver((list) => {
  window.__probe.records += list.length;
  for (const record of list) for (const node of record.addedNodes) window.__probe.added += subtreeSize(node);
}).observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
new PerformanceObserver((list) => {
  for (const entry of list.getEntries()) window.__probe.longTasks.push(entry.duration);
}).observe({ type: 'longtask', buffered: true });
"""
TYPED = "123456789"


def client_run(browser, variant, scenario, run, args, out):
    # Sampling at the poll interval makes nearly every poll carry a new sample, so both variants do
    # real rendering work on each update instead of mostly skipping unchanged polls.
    with Server(variant, app_args=["--interval-ms", str(args.poll_ms)], log_path=out / "server.log") as server:
        context = browser.new_context(viewport={"width": 1440, "height": 900})
        context.add_init_script(PROBE)
        page = context.new_page()
        cdp = context.new_cdp_session(page)
        cdp.send("Performance.enable")
        metrics = lambda: {m["name"]: m["value"] for m in cdp.send("Performance.getMetrics")["metrics"]}
        page.goto(f"{server.base}/dashboard?poll={args.poll_ms}")
        page.wait_for_function("document.querySelector('.sample-info')?.textContent.startsWith('sample #')",
                               timeout=15000)
        if scenario == "all-charts":
            ids = page.eval_on_selector_all("article.card", "cards => cards.map(c => c.dataset.metric)")
            for metric in ids:
                button = page.locator(f'article.card[data-metric="{metric}"] button[title="Show chart"]')
                if "active" not in (button.get_attribute("class") or ""):
                    button.click()
            page.wait_for_function(f"document.querySelectorAll('.chart-box').length === {len(ids)}")
        page.wait_for_timeout(args.warmup * 1000)

        page.evaluate("() => { const p = window.__probe; p.records = 0; p.added = 0; p.longTasks = [];"
                      " p.sequences = new Set(); }")
        before = metrics()
        page.wait_for_timeout(args.duration * 1000)
        after = metrics()
        probe = page.evaluate("() => ({ records: window.__probe.records, added: window.__probe.added,"
                              " longTasks: window.__probe.longTasks, updates: window.__probe.sequences.size })")
        cdp.send("HeapProfiler.collectGarbage")
        heap = metrics().get("JSHeapUsedSize", 0)

        # Typing probe: type into the threshold field slower than the poll interval.
        warn = page.locator('input[name="warn"]')
        warn.click()
        warn.fill("")
        warn.click()
        page.keyboard.type(TYPED, delay=max(60, args.poll_ms // 2))
        page.wait_for_timeout(args.poll_ms * 2)
        typed = page.evaluate("() => ({ focused: document.activeElement?.getAttribute('name'),"
                              " value: document.querySelector('input[name=\"warn\"]').value })")
        context.close()

    updates = max(probe["updates"], 1)
    delta = lambda name: after.get(name, 0) - before.get(name, 0)
    kept = sum(1 for a, b in zip(typed["value"], TYPED) if a == b)
    return {
        "variant": variant, "scenario": scenario, "run": run, "updates": probe["updates"],
        "task_ms_per_update": round(delta("TaskDuration") * 1000 / updates, 3),
        "script_ms_per_update": round(delta("ScriptDuration") * 1000 / updates, 3),
        "layouts_per_update": round(delta("LayoutCount") / updates, 3),
        "style_recalcs_per_update": round(delta("RecalcStyleCount") / updates, 3),
        "mutation_records_per_update": round(probe["records"] / updates, 2),
        "added_nodes_per_update": round(probe["added"] / updates, 2),
        "long_tasks": len(probe["longTasks"]), "long_task_ms": round(sum(probe["longTasks"]), 1),
        "js_heap_mib": round(heap / 2**20, 2), "dom_nodes": int(after.get("Nodes", 0)),
        "event_listeners": int(after.get("JSEventListeners", 0)),
        "focus_kept": int(typed["focused"] == "warn"), "keystrokes_kept_pct": round(100 * kept / len(TYPED), 1),
    }


def cmd_client(args):
    from playwright.sync_api import sync_playwright

    out = RESULTS / "client"
    out.mkdir(parents=True, exist_ok=True)
    (out / "server.log").unlink(missing_ok=True)
    rows, started = [], time.monotonic()
    total = args.runs * len(CLIENT_SCENARIOS) * len(VARIANTS)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        write_json(out / "environment.json", environment(
            browser=f"Chromium {browser.version} (headless)", runs=args.runs, durationS=args.duration,
            warmupS=args.warmup, pollMs=args.poll_ms))
        for run, order in alternating(args.runs):
            for scenario in CLIENT_SCENARIOS:
                for variant in order:
                    row = client_run(browser, variant, scenario, run, args, out)
                    rows.append(row)
                    write_csv(out / "runs.csv", rows)
                    print(f"[client {len(rows)}/{total}] run {run} {scenario:<14} {variant:<3} task/update "
                          f"{row['task_ms_per_update']:.2f} ms  layouts/update {row['layouts_per_update']:.1f}  "
                          f"focus kept {row['focus_kept']}  ({time.monotonic() - started:.0f}s)", flush=True)
        browser.close()


# --------------------------------------------------------------------------------------------
# Static metrics: size, complexity, duplication (lizard) and OO metrics (CK)
# --------------------------------------------------------------------------------------------

CK_URL = "https://repo1.maven.org/maven2/com/github/mauricioaniche/ck/0.7.0/ck-0.7.0-jar-with-dependencies.jar"
CK_JAR = ROOT / "build/tools/ck.jar"
STATIC_UNITS = {
    ("mvc", "java"): ROOT / "src/main/java/sasps/dashboard/mvc",
    ("god", "java"): ROOT / "src/main/java/sasps/dashboard/god",
    ("mvc", "js"): ROOT / "src/main/resources/dashboard/mvc",
    ("god", "js"): ROOT / "src/main/resources/dashboard/god",
}


def cmd_static(_args):
    import lizard

    out = RESULTS / "static"
    summary, functions, classes = [], [], []
    for (variant, language), directory in STATIC_UNITS.items():
        files = sorted(directory.rglob("*.java" if language == "java" else "*.js"))
        fns, nloc = [], []
        for path in files:
            info = lizard.analyze_file(str(path))
            nloc.append(info.nloc)
            for fn in info.function_list:
                fns.append(fn)
                functions.append({"variant": variant, "language": language, "file": str(path.relative_to(ROOT)),
                                  "function": fn.name, "nloc": fn.nloc, "ccn": fn.cyclomatic_complexity})
        dup = subprocess.run([sys.executable, "-m", "lizard", "-Eduplicate", *map(str, files)],
                             capture_output=True, text=True).stdout
        dup_match = re.search(r"Total duplicate rate:\s*([\d.]+)%", dup)
        types = sum(len(re.findall(r"^\s*(?:public\s+|private\s+|static\s+|final\s+)*(?:class|enum|record|interface)\s"
                                   if language == "java" else r"^\s*(?:export\s+)?class\s", p.read_text(), re.M))
                    for p in files)
        ccn = [f.cyclomatic_complexity for f in fns] or [0]
        lengths = [f.nloc for f in fns] or [0]
        values = {"files": len(files), "types": types, "nloc": sum(nloc), "max_file_nloc": max(nloc or [0]),
                  "functions": len(fns), "ccn_total": sum(ccn), "ccn_avg": round(statistics.mean(ccn), 2),
                  "ccn_max": max(ccn), "functions_ccn_over_10": sum(c > 10 for c in ccn),
                  "function_nloc_avg": round(statistics.mean(lengths), 2), "function_nloc_max": max(lengths),
                  "duplicate_pct": float(dup_match.group(1)) if dup_match else 0.0}
        if language == "java":
            if not CK_JAR.exists():
                CK_JAR.parent.mkdir(parents=True, exist_ok=True)
                urllib.request.urlretrieve(CK_URL, CK_JAR)
            with tempfile.TemporaryDirectory() as tmp:
                subprocess.run([tool("java"), "-jar", str(CK_JAR), str(directory), "false", "0", "false", f"{tmp}/"],
                               check=True, capture_output=True)
                ck = read_csv(Path(tmp) / "class.csv")
            for row in ck:
                classes.append({"variant": variant, "class": row["class"].rsplit(".", 1)[-1], "type": row["type"],
                                **{k: int(float(row[k])) for k in ("cbo", "fanout", "wmc", "rfc", "lcom", "loc",
                                                                    "totalMethodsQty", "totalFieldsQty")}})
            col = lambda key: [int(float(r[key])) for r in ck] or [0]
            values.update({"ck_types": len(ck), "cbo_max": max(col("cbo")), "wmc_max": max(col("wmc")),
                           "rfc_max": max(col("rfc")), "lcom_max": max(col("lcom"))})
        summary += [{"variant": variant, "language": language, "metric": k, "value": v} for k, v in values.items()]
    write_csv(out / "summary.csv", summary)
    write_csv(out / "functions.csv", functions)
    write_csv(out / "ck_classes.csv", classes)
    for language in ("java", "js"):
        print(f"\n{language.upper():<22} {'mvc':>8} {'god':>8}")
        for metric in [r["metric"] for r in summary if r["variant"] == "mvc" and r["language"] == language]:
            v = {r["variant"]: r["value"] for r in summary if r["language"] == language and r["metric"] == metric}
            print(f"{metric:<22} {v.get('mvc', ''):>8} {v.get('god', ''):>8}")


# --------------------------------------------------------------------------------------------
# Analysis: per-run comparison (median, IQR, Mann-Whitney U, verdict), tables and charts
# --------------------------------------------------------------------------------------------

COLORS = {"mvc": "#127fbf", "god": "#d64545"}
# Verdict rule (fixed before looking at results): a variant is "better" only if the two-sided
# Mann-Whitney U test gives p < ALPHA and, as an effect-size filter, its median is better by at
# least MIN_DIFF_PCT and the two IQR ranges (middle 50 % of runs) do not overlap; else "similar".
ALPHA = 0.05
MIN_DIFF_PCT = 1.0
# ps and /proc report process CPU in 10 ms steps; below ~50 steps per window the quantisation
# (identical medians, ±10 ms per run) dominates, so CPU per request is reported as not measurable.
CPU_RESOLUTION_MS = 10
CPU_MIN_STEPS = 50
SERVER_METRICS = [  # (only in scenario, source, endpoint, column, label, unit, higher is better)
    (None, "latency", "status", "p50_ms", "status p50", "ms", False),
    (None, "latency", "status", "p99_ms", "status p99", "ms", False),
    (None, "latency", "history", "p50_ms", "history?since p50", "ms", False),
    (None, "resources", None, "cpu_ms_per_req", "server CPU / request", "ms", False),
    (None, "resources", None, "alloc_bytes_per_req", "allocated / request", "B", False),
    ("saturation", "latency", "status", "throughput_rps", "status throughput", "req/s", True),
    ("saturation", "resources", None, "gc_count", "GC collections in window", "", False),
    ("saturation", "resources", None, "gc_pause_ms", "GC pause total in window", "ms", False),
    ("write-mix", "latency", "put", "p50_ms", "update (PUT) p50", "ms", False),
    ("write-mix", "latency", "put", "p99_ms", "update (PUT) p99", "ms", False),
    ("write-mix", "latency", "raw", "p50_ms", "read-after-write p50", "ms", False),
    ("write-mix", "latency", "raw", "p99_ms", "read-after-write p99", "ms", False),
]
CLIENT_METRICS = [  # (column, label, unit, higher is better)
    ("task_ms_per_update", "main-thread task time / update", "ms", False),
    ("script_ms_per_update", "script time / update", "ms", False),
    ("layouts_per_update", "layouts / update", "", False),
    ("style_recalcs_per_update", "style recalculations / update", "", False),
    ("mutation_records_per_update", "DOM mutation records / update", "", False),
    ("added_nodes_per_update", "DOM nodes inserted / update", "", False),
    ("long_tasks", "long tasks (>50 ms) in window", "", False),
    ("js_heap_mib", "JS heap after GC", "MiB", False),
    ("keystrokes_kept_pct", "keystrokes kept while polling", "%", True),
    ("focus_kept", "threshold input kept focus", "share", True),
]


def mann_whitney(mvc, god):
    """Two-sided Mann-Whitney U (U of the God sample). Exact distribution when there are no ties,
    as the M1 plan asks; with ties scipy's exact method is invalid, so the tie-corrected normal
    approximation is used instead."""
    from scipy.stats import mannwhitneyu

    combined = np.concatenate([mvc, god])
    if np.all(combined == combined[0]):
        return float(mvc.size * god.size / 2), 1.0, "identical"
    method = "exact" if np.unique(combined).size == combined.size else "asymptotic"
    result = mannwhitneyu(god, mvc, alternative="two-sided", method=method)
    return float(result.statistic), float(result.pvalue), method


def compare(family, scenario, label, unit, higher_is_better, values, not_measurable=None):
    mvc, god = np.array(values.get("mvc", []), float), np.array(values.get("god", []), float)
    if not mvc.size or not god.size:
        return None
    (m25, m50, m75), (g25, g50, g75) = np.percentile(mvc, [25, 50, 75]), np.percentile(god, [25, 50, 75])
    diff_pct = (g50 - m50) / m50 * 100 if m50 else (0.0 if g50 == m50 else float("inf"))
    u, p, method = mann_whitney(mvc, god)
    separated = m75 < g25 or g75 < m25
    if not_measurable:
        verdict = "not measurable"
    elif p >= ALPHA or not separated or abs(diff_pct) < MIN_DIFF_PCT:
        verdict = "similar"
    else:
        verdict = "MVC better" if (m50 > g50) == higher_is_better else "God better"
    return {"family": family, "scenario": scenario, "metric": label, "unit": unit, "runs": int(mvc.size),
            "mvc_median": float(m50), "mvc_iqr": float(m75 - m25), "god_median": float(g50),
            "god_iqr": float(g75 - g25), "diff_pct": float(diff_pct), "u": u, "p": p, "test": method,
            "verdict": verdict, "note": not_measurable or ""}


def by_variant(rows, column, scale=1.0, **filters):
    out = defaultdict(list)
    for row in rows:
        if all(row.get(k) == v for k, v in filters.items()):
            out[row["variant"]].append(float(row[column]) * scale)
    return out


def fmt(value, unit=""):
    if value != value:
        return "–"
    text = f"{value:,.0f}" if abs(value) >= 1000 else f"{value:.1f}" if abs(value) >= 10 else f"{value:.3g}"
    return f"{text} {unit}".strip()


def panel(ax, values, title, ylabel="", ylim=None):
    """Box per variant, every run as a dot, medians labelled; own y-axis from 0."""
    rng = np.random.default_rng(7)
    medians = {}
    for i, variant in enumerate(VARIANTS):
        data = np.array(values.get(variant, []), float)
        if not data.size:
            continue
        box = ax.boxplot([data], positions=[i], widths=0.5, patch_artist=True, showfliers=False)
        box["boxes"][0].set(facecolor=COLORS[variant], alpha=0.25, edgecolor=COLORS[variant])
        for line in box["whiskers"] + box["caps"]:
            line.set_color(COLORS[variant])
        box["medians"][0].set(color=COLORS[variant], linewidth=2.5)
        ax.scatter(i + rng.uniform(-0.12, 0.12, data.size), data, s=16, color=COLORS[variant],
                   edgecolor="white", linewidth=0.5, zorder=3)
        medians[variant] = float(np.median(data))
        ax.text(i + 0.3, medians[variant], fmt(medians[variant]), va="center", fontsize=8,
                color=COLORS[variant], fontweight="bold")
    if len(medians) == 2 and medians["mvc"]:
        title += f"\nGod vs MVC {(medians['god'] - medians['mvc']) / medians['mvc'] * 100:+.0f} %"
    ax.set_title(title, fontsize=9.5)
    ax.set_xticks(range(len(VARIANTS)))
    ax.set_xticklabels(["MVC", "God"], fontsize=9)
    for tick, variant in zip(ax.get_xticklabels(), VARIANTS):
        tick.set_color(COLORS[variant])
    ax.set_xlim(-0.6, 1.95)
    ax.set_ylim(*(ylim or (0, ax.get_ylim()[1] * 1.08)))
    ax.set_ylabel(ylabel, fontsize=9)
    ax.tick_params(axis="y", labelsize=8)
    ax.grid(axis="y", alpha=0.3)


def figure(plt, path, title, cells, rows, cols, width=2.7, height=3.0):
    """cells: list of (row, col, values, title, ylabel, ylim)."""
    fig, axes = plt.subplots(rows, cols, figsize=(cols * width + 0.6, rows * height + 0.9), squeeze=False)
    for r, c, values, panel_title, ylabel, ylim in cells:
        panel(axes[r][c], values, panel_title, ylabel, ylim)
    fig.suptitle(title, fontsize=12, fontweight="bold")
    fig.text(0.5, 0.005, "Dots = runs (fresh JVM / browser each). Box = IQR (middle 50 % of runs), thick line = median.",
             ha="center", fontsize=8, color="#555")
    fig.tight_layout(rect=(0, 0.03, 1, 0.97))
    fig.savefig(path, dpi=130)
    plt.close(fig)


def charts(latency, resources, runs):
    import matplotlib

    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    out = RESULTS / "charts"
    out.mkdir(parents=True, exist_ok=True)
    scenarios = list(SERVER_SCENARIOS)
    if latency:
        figure(plt, out / "server_latency.png", "Server: GET /dashboard/api/status latency", [
            (r, c, by_variant(latency, col, scenario=s, endpoint="status"), s, label if c == 0 else "", None)
            for r, (col, label) in enumerate([("p50_ms", "p50 (ms)"), ("p99_ms", "p99 (ms)")])
            for c, s in enumerate(scenarios)], 2, len(scenarios))
        figure(plt, out / "server_resources.png", "Server: resource cost per request (whole JVM)", [
            (r, c, by_variant(resources, col, scale, scenario=s), s, label if c == 0 else "", None)
            for r, (col, scale, label) in enumerate([("cpu_ms_per_req", 1.0, "CPU per request (ms)"),
                                                     ("alloc_bytes_per_req", 1 / 1024, "allocated per request (KiB)")])
            for c, s in enumerate(scenarios)], 2, len(scenarios))
        write_mix = [("put", "p50_ms", "update (PUT) p50"), ("put", "p99_ms", "update (PUT) p99"),
                     ("raw", "p50_ms", "read-after-write p50"), ("raw", "p99_ms", "read-after-write p99")]
        figure(plt, out / "server_write_mix.png", "Server write-mix: 10 clients, 10 % threshold updates", [
            (0, c, by_variant(latency, col, scenario="write-mix", endpoint=ep), t, "ms" if c == 0 else "", None)
            for c, (ep, col, t) in enumerate(write_mix)], 1, len(write_mix))
    if runs:
        metrics = [(c, t, u) for c, t, u, _ in CLIENT_METRICS if c not in ("long_tasks",)]
        figure(plt, out / "client_update_cost.png", "Browser: cost of one update (rows: 4 charts / all 19 charts)", [
            (r, c, by_variant(runs, col, scenario=s), t, f"{s}\n{u}" if c == 0 else u,
             (0, 105) if col == "keystrokes_kept_pct" else (0, 1.05) if col == "focus_kept" else None)
            for r, s in enumerate(CLIENT_SCENARIOS) for c, (col, t, u) in enumerate(metrics)],
            2, len(metrics), width=2.4)


def table(results):
    lines = ["| Scenario | Metric | MVC median [IQR] | God median [IQR] | God vs MVC | U | p | Verdict |",
             "|---|---|---|---|---|---|---|---|"]
    for r in results:
        diff = "–" if r["diff_pct"] != r["diff_pct"] else f"{r['diff_pct']:+.1f} %"
        verdict = r["verdict"] if r["verdict"] in ("similar", "not measurable") else f"**{r['verdict']}**"
        lines.append(f"| {r['scenario']} | {r['metric']} | {fmt(r['mvc_median'], r['unit'])} [{fmt(r['mvc_iqr'])}] "
                     f"| {fmt(r['god_median'], r['unit'])} [{fmt(r['god_iqr'])}] | {diff} | {r['u']:g} "
                     f"| {r['p']:.2g} | {verdict} |")
    return "\n".join(lines)


def cpu_not_measurable(resources, scenario):
    window_cpu = [float(r["cpu_ms"]) for r in resources if r["scenario"] == scenario]
    if window_cpu and float(np.median(window_cpu)) < CPU_MIN_STEPS * CPU_RESOLUTION_MS:
        return (f"median {np.median(window_cpu):.0f} ms CPU per window = fewer than {CPU_MIN_STEPS} "
                f"steps of the {CPU_RESOLUTION_MS} ms ps/proc resolution")
    return None


def cmd_analyze(_args):
    latency, resources = read_csv(RESULTS / "server/latency.csv"), read_csv(RESULTS / "server/resources.csv")
    runs, static = read_csv(RESULTS / "client/runs.csv"), read_csv(RESULTS / "static/summary.csv")
    server = []
    for scenario in SERVER_SCENARIOS:
        for only, source, endpoint, column, label, unit, higher in SERVER_METRICS:
            if only in (None, scenario):
                filters = {"scenario": scenario, **({"endpoint": endpoint} if endpoint else {})}
                result = compare("server", scenario, label, unit, higher,
                                 by_variant(latency if source == "latency" else resources, column, **filters),
                                 cpu_not_measurable(resources, scenario) if column == "cpu_ms_per_req" else None)
                server += [result] if result else []
    client = [r for s in CLIENT_SCENARIOS for c, label, unit, higher in CLIENT_METRICS
              if (r := compare("client", s, label, unit, higher, by_variant(runs, c, scenario=s)))]
    write_csv(RESULTS / "comparison.csv", server + client)
    charts(latency, resources, runs)
    static_rows = defaultdict(dict)
    for row in static:
        static_rows[(row["language"], row["metric"])][row["variant"]] = row["value"]
    static_table = ["| Code | Metric | MVC | God |", "|---|---|---|---|"] + [
        f"| {lang} | {metric} | {v.get('mvc', '')} | {v.get('god', '')} |" for (lang, metric), v in static_rows.items()]
    (RESULTS / "summary.md").write_text("\n\n".join([
        "# Generated results (bench.py analyze)",
        "Medians over runs of the per-run value; IQR = spread of the middle 50 % of runs; U and p = two-sided "
        "Mann-Whitney U test of the per-run values (exact when there are no ties). Verdict: a variant is better "
        f"only if p < {ALPHA:g}, its median is better by at least {MIN_DIFF_PCT:g} % and the IQR ranges do not "
        "overlap; otherwise similar. CPU per request is not measurable when the window holds fewer than "
        f"{CPU_MIN_STEPS} steps of the {CPU_RESOLUTION_MS} ms CPU clock. Charts: charts/*.png.",
        "## Server", table(server) if server else "_not run_",
        "## Browser", table(client) if client else "_not run_",
        "## Static", "\n".join(static_table) if static else "_not run_"]) + "\n")
    tally = Counter(r["verdict"] for r in server + client)
    print(f"{len(server)} server and {len(client)} browser comparisons: " +
          ", ".join(f"{v} {tally[v]}" for v in ("MVC better", "similar", "God better", "not measurable")) +
          f" -> {RESULTS / 'summary.md'}")
    for r in server + client:
        if r["verdict"] not in ("similar", "not measurable"):
            print(f"  {r['verdict']:<10} {r['family']:<6} {r['scenario']:<14} {r['metric']:<32} "
                  f"MVC {fmt(r['mvc_median'], r['unit']):>12}  God {fmt(r['god_median'], r['unit']):>12}  "
                  f"{r['diff_pct']:+7.1f} %  p {r['p']:.2g}")


# --------------------------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    server = sub.add_parser("server", help="API latency, throughput, CPU, allocation, GC")
    server.add_argument("--runs", type=int, default=10)
    server.add_argument("--duration", type=int, default=10, help="measurement window (s)")
    server.add_argument("--warmup", type=int, default=5, help="warm-up before the window (s)")
    server.add_argument("--scenarios", nargs="+", default=list(SERVER_SCENARIOS), choices=list(SERVER_SCENARIOS))
    server.add_argument("--keep-raw", action="store_true", help="keep gzipped per-request latencies")
    client = sub.add_parser("client", help="browser update cost and typing while polling")
    client.add_argument("--runs", type=int, default=10)
    client.add_argument("--duration", type=int, default=15, help="measurement window (s)")
    client.add_argument("--warmup", type=int, default=3, help="seconds after load before measuring")
    client.add_argument("--poll-ms", type=int, default=250, help="dashboard poll and server sampling interval")
    jit = sub.add_parser("jit", help="JIT compilations and deoptimizations (diagnostic)")
    jit.add_argument("--runs", type=int, default=3)
    jit.add_argument("--duration", type=int, default=15, help="load duration from JVM start (s)")
    sub.add_parser("static", help="lizard and CK metrics")
    sub.add_parser("analyze", help="statistics, summary.md and charts from results/")
    everything = sub.add_parser("all", help="static, server, client, jit, analyze")
    everything.add_argument("--quick", action="store_true", help="tiny runs to smoke-test the harness")
    args = parser.parse_args()

    if args.command in ("server", "client", "jit", "all"):
        build_jar()
    if args.command != "all":
        {"server": cmd_server, "client": cmd_client, "jit": cmd_jit, "static": cmd_static,
         "analyze": cmd_analyze}[args.command](args)
        return
    quick = args.quick
    cmd_static(args)
    cmd_server(argparse.Namespace(runs=2 if quick else 10, duration=3 if quick else 10, warmup=1 if quick else 5,
                                  scenarios=list(SERVER_SCENARIOS), keep_raw=False))
    cmd_client(argparse.Namespace(runs=2 if quick else 10, duration=3 if quick else 15, warmup=1 if quick else 3,
                                  poll_ms=250))
    cmd_jit(argparse.Namespace(runs=1 if quick else 3, duration=5 if quick else 15))
    cmd_analyze(args)


if __name__ == "__main__":
    main()
