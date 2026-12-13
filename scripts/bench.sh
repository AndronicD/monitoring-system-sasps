#!/usr/bin/env bash
# Usage: scripts/bench.sh [--preset quick|full] [--scenario NAME]... [--runs N] [--out DIR] [--from-csv FILE]
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build.sh
java --add-modules jdk.httpserver -cp build/resource-monitor.jar sasps.bench.BenchmarkRunner "$@"
