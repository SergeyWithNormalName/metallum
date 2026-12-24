#!/bin/bash
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
HELPER="$ROOT/tools/metal_benchmark_failure_lifecycle.sh"
ANALYZER="$ROOT/tools/metal_benchmark_report.py"
tmp=$(mktemp -d "${TMPDIR:-/tmp}/metallum-failure-lifecycle.XXXXXX")
trap 'rm -rf "$tmp"' EXIT

assert_report() {
    local path=$1 expected_stage=$2 expected_raw=$3 expected_reason=$4
    python3 - "$path" "$expected_stage" "$expected_raw" "$expected_reason" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
obj = json.loads(p.read_text())
assert obj["acceptance_status"] == "FAIL", obj
assert obj["accepted"] is False, obj
assert obj["failure_stage"] == sys.argv[2], obj
assert obj["raw_report_present"] is (sys.argv[3] == "yes"), obj
assert obj["stderr_log_present"] is True, obj
assert pathlib.Path(obj["stderr_log"]).is_file(), obj
assert sys.argv[4] in pathlib.Path(obj["stderr_log"]).read_text(), obj
assert obj["failure_reason"] == sys.argv[4], obj
PY
}

run_cleanup_case() {
    local kind=$1 output="$tmp/$1" expected_stage=early raw=no reason="synthetic $1 failure"
    mkdir -p "$output"
    if [ "$kind" = transcript ]; then expected_stage=measurement; raw=yes; fi
    set +e
    bash -c '
        set -euo pipefail
        HELPER=$1; ANALYZER=$2; out=$3; kind=$4; reason=$5
        . "$HELPER"
        SUMMARY_JSON="$out/run.summary.json"
        RAW_REPORT="$out/run.raw.jsonl"
        MINECRAFT_LOG="$out/run.minecraft.log"
        CONSOLE_LOG="$out/run.console.log"
        TRANSCRIPT_LOG="$out/run.transcript.log"
        STDERR_LOG="$out/run.stderr.log"
        FAILURE_REASON="$reason"
        finish_transcript() { printf "transcript closed\n" >> "$TRANSCRIPT_LOG"; }
        if [ "$kind" = transcript ]; then
            printf "{\"partial\":true}\n" > "$RAW_REPORT"
            printf "METALLUM_BENCHMARK EVENT=FAIL reason=synthetic\n" > "$MINECRAFT_LOG"
            printf "partial console\n" > "$CONSOLE_LOG"
            trap '\''metallum_transcript_only_cleanup 2'\'' EXIT
        else
            trap '\''metallum_early_cleanup 2'\'' EXIT
        fi
        exit 2
    ' bash "$HELPER" "$ANALYZER" "$output" "$kind" "$reason" 2>"$output/observed.stderr"
    status=$?
    set -e
    [ "$status" -eq 2 ] || { echo "$kind cleanup exit=$status" >&2; return 1; }
    assert_report "$output/run.summary.json" "$expected_stage" "$raw" "$reason"
}

run_cleanup_case early
run_cleanup_case transcript

# Exercise the real launcher isolation guard with a stub pgrep operational
# error. The runner must persist FAIL and exit before preflight/build/GUI.
mkdir -p "$tmp/bin" "$tmp/runner-out"
cat > "$tmp/bin/pgrep" <<'SH'
#!/bin/sh
echo "Cannot get process list" >&2
exit 3
SH
cat > "$tmp/bin/uname" <<'SH'
#!/bin/sh
case "$1" in -s) echo Darwin ;; -m) echo arm64 ;; *) exit 2 ;; esac
SH
chmod +x "$tmp/bin/pgrep" "$tmp/bin/uname"
set +e
PATH="$tmp/bin:$PATH" METALLUM_L2_FAILURE_REPORT_DIR="$tmp/runner-out" \
    bash "$ROOT/scripts/run_metal_benchmark.sh" --preflight-only \
    > "$tmp/runner.stdout" 2> "$tmp/runner.stderr"
runner_status=$?
set -e
[ "$runner_status" -eq 2 ] || { echo "runner status=$runner_status; expected 2" >&2; exit 1; }
summary=$(find "$tmp/runner-out" -name '*.summary.json' -print -quit)
[ -n "$summary" ] || { echo "runner FAIL summary missing" >&2; exit 1; }
python3 - "$summary" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1]); obj = json.loads(p.read_text())
assert obj["acceptance_status"] == "FAIL" and obj["accepted"] is False, obj
assert obj["failure_stage"] == "early", obj
assert "could not prove Minecraft process isolation" in obj["failure_reason"], obj
stderr = pathlib.Path(obj["stderr_log"])
assert stderr.is_file() and stderr.stat().st_size > 0, obj
assert "Cannot get process list" in stderr.read_text(), stderr
PY
! rg -q 'Building the exact|Benchmark preflight passed' "$tmp/runner.stdout"
! rg -q 'Building the exact|Benchmark preflight passed' "$tmp/runner.stderr"

# Documented pgrep(1) status 1 is accepted only with empty streams.
cat > "$tmp/bin/pgrep" <<'SH'
#!/bin/sh
exit 1
SH
chmod +x "$tmp/bin/pgrep"
PATH="$tmp/bin:$PATH" bash -c '. "$1"; metallum_process_isolation_error test; [ -z "$PROCESS_ISOLATION_ERROR" ]' \
    bash "$HELPER"

for query_status in 1 2 3; do
    cat > "$tmp/bin/pgrep" <<SH
#!/bin/sh
if [ "$query_status" -eq 1 ]; then echo "Cannot get process list" >&2; fi
exit "$query_status"
SH
    chmod +x "$tmp/bin/pgrep"
    if PATH="$tmp/bin:$PATH" bash -c '. "$1"; metallum_process_isolation_error test' \
        bash "$HELPER"; then
        echo "pgrep status=$query_status was incorrectly accepted" >&2
        exit 1
    fi
done
echo "benchmark failure lifecycle integration tests passed"
