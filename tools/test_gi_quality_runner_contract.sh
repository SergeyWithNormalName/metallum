#!/bin/bash
# Real preflight-only application/restoration proof, starting both arms from GI_OFF.
set -euo pipefail
SOURCE_ROOT=$(cd "$(dirname "$0")/.." && pwd)
TEST_ROOT=$(mktemp -d "${TMPDIR:-/tmp}/metallum-g7-isolated.XXXXXX")
cleanup_test_root() {
    python3 - "$TEST_ROOT" <<'PYCLEAN'
import os, shutil, sys
from pathlib import Path
root = Path(sys.argv[1])
for directory, dirs, _ in os.walk(root, followlinks=False):
    os.chmod(directory, os.stat(directory, follow_symlinks=False).st_mode | 0o700, follow_symlinks=False)
shutil.rmtree(root)
PYCLEAN
}
trap cleanup_test_root EXIT
python3 - "$SOURCE_ROOT" "$TEST_ROOT" <<'PYROOT'
from pathlib import Path
import shutil, subprocess, sys
source, target = map(Path, sys.argv[1:])
subprocess.run(['git', 'clone', '--shared', '--no-checkout', '--quiet', str(source), str(target)], check=True)
for entry in source.iterdir():
    if entry.name == '.gitignore':
        shutil.copy2(entry, target / entry.name)
    elif entry.name not in {'run', 'scripts', '.git'}:
        (target / entry.name).symlink_to(entry, target_is_directory=entry.is_dir())
(target / 'scripts').mkdir()
shutil.copy2(source / 'scripts/run_metal_benchmark.sh', target / 'scripts/run_metal_benchmark.sh')
(target / 'run').mkdir()
for name in ('config', 'benchmark-fixtures'):
    shutil.copytree(source / 'run' / name, target / 'run' / name)
shutil.copy2(source / 'run/options.txt', target / 'run/options.txt')
for name in ('data', 'resourcepacks'):
    (target / 'run' / name).symlink_to(source / 'run' / name, target_is_directory=True)
(target / 'run/saves').mkdir()
PYROOT
ROOT="$TEST_ROOT"
RUNNER="$ROOT/scripts/run_metal_benchmark.sh"
files=("$ROOT/run/options.txt" "$ROOT/run/config/metallum-hdr.properties" \
       "$ROOT/run/config/metallum-renderer.properties" "$ROOT/run/config/metallum-metalfx.properties" \
       "$ROOT/run/config/metallum-metalfx-temporal.properties")
backup=$(mktemp -d "${TMPDIR:-/tmp}/metallum-g7-preflight-test.XXXXXX")
for index in 0 1 2 3 4; do cp "${files[$index]}" "$backup/$index"; done
cleanup() {
    status=$?
    trap - EXIT
    for index in 0 1 2 3 4; do cp "$backup/$index" "${files[$index]}" || status=2; done
    for index in 0 1 2 3 4; do cmp -s "$backup/$index" "${files[$index]}" || status=2; done
    python3 - "$backup" <<'PYCLEAN'
import shutil, sys
shutil.rmtree(sys.argv[1])
PYCLEAN
    cleanup_test_root
    exit "$status"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
fail() { echo "G7 quality runner contract FAILED: $*" >&2; exit 1; }
# Give the preflight an explicit OFF launcher state, regardless of the user's current preference.
python3 - "${files[2]}" <<'PY'
from pathlib import Path
import sys,re
path=Path(sys.argv[1]); value=path.read_text()
value,n=re.subn(r'(?m)^globalIllumination=.*$', 'globalIllumination=off', value)
if n != 1: raise SystemExit('renderer config requires exactly one globalIllumination property')
path.write_text(value)
PY
for index in 0 1 2 3 4; do cp "${files[$index]}" "$backup/off-$index"; done
restored() {
    for index in 0 1 2 3 4; do cmp -s "$backup/off-$index" "${files[$index]}" || fail "runtime file $index was not restored byte-for-byte"; done
}
# The current renderer writes schema 6; schema 5 remains a supported migration input.
for schema in 5 6 7; do
    python3 - "${files[2]}" "$schema" <<'PYSCHEMA'
from pathlib import Path
import re, sys
path = Path(sys.argv[1])
value, count = re.subn(r'(?m)^schemaVersion=.*$', 'schemaVersion=' + sys.argv[2], path.read_text())
if count != 1: raise SystemExit('renderer config requires exactly one schemaVersion')
path.write_text(value)
PYSCHEMA
    cp "${files[2]}" "$backup/schema-before"
    if output=$("$RUNNER" --gi-quality off --preflight-only --label "gi-schema-$schema" 2>&1); then
        [ "$schema" != 7 ] || fail "unknown renderer schema was accepted"
    else
        [ "$schema" = 7 ] || fail "renderer schema $schema preflight failed: $output"
        printf '%s\n' "$output" | grep -Fq 'renderer schemaVersion must be 5 or 6' \
            || fail "unknown schema failed for an unrelated reason"
    fi
    cmp -s "$backup/schema-before" "${files[2]}" || fail "schema $schema preflight changed the renderer config"
done
cp "$backup/off-2" "${files[2]}"
restored
for profile in native balanced-1920; do
for arm in on off; do
    output=$(METALLUM_GI_LIVE_COVERAGE_TRACE=0 METALLUM_GI_VISUAL_VIDEO=0 \
        "$RUNNER" --gi-quality "$arm" --gi-quality-profile "$profile" --preflight-only --label "gi-quality-preflight-contract-$arm" 2>&1) \
        || fail "$arm preflight failed: $output"
    runtime=off; [ "$arm" = off ] || runtime=g6_live
    printf '%s\n' "$output" | grep -Fq "GI_QUALITY_REQUEST arm=$arm runtime=$runtime tier=C route=gi-quality-overworld-v1 status=REQUESTED" \
        || fail "$arm did not select its exact G7 arm/profile"
    printf '%s\n' "$output" | grep -Fq 'frames: 1800 warmup + 3000 measurement' || fail "$arm changed the Tier C frame budget"
    printf '%s\n' "$output" | grep -Fq 'FI runtime settings restored and byte-verified' || fail "$arm did not apply+restore temporary settings"
    printf '%s\n' "$output" | grep -Fq 'GI_QUALITY_TEARDOWN' && fail 'preflight fabricated runtime teardown evidence'
    restored
    for flag in METALLUM_GI_LIVE_COVERAGE_TRACE METALLUM_GI_VISUAL_VIDEO; do
        if env "$flag=1" "$RUNNER" --gi-quality "$arm" --gi-quality-profile "$profile" --preflight-only > "$backup/rejected.log" 2>&1; then
            fail "$arm admitted $flag diagnostic instrumentation"
        fi
        grep -Fq -- '--gi-quality rejects GI coverage/video diagnostics' "$backup/rejected.log" || fail "unexpected rejection for $flag"
        restored
    done
done
done
# Long warmup with detailed timing remains diagnostic, including a 3000-frame capture.
for arm in on off; do
for frames in 600 900 3000; do
    output=$(METALLUM_L2_WARMUP_FRAMES=1800 METALLUM_L2_MEASURE_FRAMES=$frames \
        METALLUM_L2_TIMING_DETAIL=1 METALLUM_L2_METAL_VALIDATION=0 \
        METALLUM_GI_LIVE_COVERAGE_TRACE=0 METALLUM_GI_VISUAL_VIDEO=0 \
        "$RUNNER" --gi-quality "$arm" --gi-quality-profile balanced-1920 --preflight-only \
        --label "gi-quality-long-warmup-$arm-$frames" 2>&1) || fail "long-warmup B failed:$output"
    runtime=off; [ "$arm" = off ] || runtime=g6_live
    printf '%s\n' "$output" | grep -Fq "GI_QUALITY_REQUEST arm=$arm runtime=$runtime tier=B route=gi-quality-overworld-v1 status=REQUESTED" \
        || fail "detail capture was not classified B"
    printf '%s\n' "$output" | grep -Fq "frames:1800 warmup + $frames measurement" \
        || printf '%s\n' "$output" | grep -Fq "frames: 1800 warmup + $frames measurement" \
        || fail "B frame budget changed"
    printf '%s\n' "$output" | grep -Fq 'GI_QUALITY_TEARDOWN' && fail 'B preflight fabricated runtime evidence'
    restored
done
done
for budget in '900:600:1' '600:3000:1' '1800:1200:1' '1800:600:0'; do
    IFS=: read -r warmup frames detail <<< "$budget"
    if METALLUM_L2_WARMUP_FRAMES=$warmup METALLUM_L2_MEASURE_FRAMES=$frames \
        METALLUM_L2_TIMING_DETAIL=$detail "$RUNNER" --gi-quality on --preflight-only > "$backup/rejected.log" 2>&1; then
        fail "unsupported G7 budget $budget was accepted"
    fi
    restored
done
if "$RUNNER" --gi-quality on --gi-quality-profile unknown --preflight-only > "$backup/rejected.log" 2>&1; then fail 'unknown quality profile was accepted'; fi
restored
if METALLUM_L2_WIDTH=1921 "$RUNNER" --gi-quality on --gi-quality-profile balanced-1920 --preflight-only > "$backup/rejected.log" 2>&1; then fail 'target dimension drift was accepted'; fi
restored
echo 'G7 quality runner ON/OFF application and five-file restoration contract passed'
