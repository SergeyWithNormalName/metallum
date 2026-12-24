#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
RUNNER="$ROOT/scripts/run_metal_benchmark.sh"
ROUTE="$ROOT/benchmark/routes/hdrtest-spatial-fi-motion-v1.json"
STATIC_ROUTE="$ROOT/benchmark/routes/hdrtest-static-v1.json"

fail() {
    echo "Spatial FI runner contract FAILED: $*" >&2
    exit 1
}

bash -n "$RUNNER" || fail "runner shell syntax failed"
python3 - "$ROUTE" <<'PYROUTE' || exit 1
import json, math, sys
r = json.load(open(sys.argv[1], encoding="utf-8"))
assert r["id"] == "hdrtest-spatial-fi-motion-v1"
d = r["l6_dynamic_shadow"]
o = d["camera_orbit"]
p = d["entity_probes"]
assert d["held_item"] == "minecraft:torch" and p["count"] == 4
assert (o["radius"], o["yaw_amplitude_degrees"], o["pitch_amplitude_degrees"]) == (0.5, 4.0, 3.0)
assert p["origin"] == [84.43, 75.0, -99.2] and p["radius"] == 0.75
max_yaw = max_pitch = 0.0
for frame in range(o["period_frames"]):
    phase = math.tau * frame / o["period_frames"]
    cx = r["position"][0] + o["radius"] * (math.cos(phase) - 1.0)
    cz = r["position"][2] + o["radius"] * math.sin(phase)
    yaw = math.radians(r["rotation"]["yaw"] + o["yaw_amplitude_degrees"] * math.sin(phase))
    pitch = math.radians(r["rotation"]["pitch"] + o["pitch_amplitude_degrees"] * math.sin(phase))
    for index in range(p["count"]):
        q = math.tau * frame / p["period_frames"] + math.tau * index / p["count"]
        x = p["origin"][0] + p["radius"] * math.cos(q)
        y = p["origin"][1] + p["vertical_amplitude"] * math.sin(2.0 * q)
        z = p["origin"][2] + p["radius"] * math.sin(q)
        dx, dy, dz = x-cx, y-(r["position"][1]+1.62), z-cz
        bearing = math.degrees(math.atan2(-dx, dz))
        yaw_delta = (bearing-math.degrees(yaw)+180.0) % 360.0 - 180.0
        target_pitch = math.degrees(math.atan2(-dy, math.hypot(dx,dz)))
        max_yaw = max(max_yaw, abs(yaw_delta))
        max_pitch = max(max_pitch, abs(target_pitch-math.degrees(pitch)))
assert max_yaw < 30.0 and max_pitch < 18.0, (max_yaw, max_pitch)
print(f"L6 probes stay in conservative view cone: max yaw={max_yaw:.2f} deg, pitch={max_pitch:.2f} deg")
PYROUTE

settings_fingerprint() {
    shasum -a 256 \
        "$ROOT/run/options.txt" \
        "$ROOT/run/config/metallum-hdr.properties" \
        "$ROOT/run/config/metallum-renderer.properties" \
        "$ROOT/run/config/metallum-metalfx.properties" \
        "$ROOT/run/config/metallum-metalfx-temporal.properties"
    if [ -f "$ROOT/run/config/metallum-thin-sss.properties" ]; then
        shasum -a 256 "$ROOT/run/config/metallum-thin-sss.properties"
    else
        echo "absent  run/config/metallum-thin-sss.properties"
    fi
}
before=$(settings_fingerprint)
output=$(
    env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
        METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
        METALLUM_L2_TIMING_DETAIL=1 METALLUM_L2_METAL_VALIDATION=1 \
        MTL_SHADER_VALIDATION=1 MTL_SHADER_VALIDATION_REPORT_TO_STDERR=1 \
        bash "$RUNNER" --spatial-fi-validation --route "$STATIC_ROUTE" \
        --preflight-only --label spatial-fi-static-route-contract 2>&1
) || fail "static Spatial FI preflight rejected the controlled route"
printf '%s\n' "$output"
printf '%s\n' "$output" | grep -Fq "MetalFX: Spatial FI validation route=hdrtest-static-v1" \
    || fail "preflight did not select the static route"
printf '%s\n' "$output" | grep -Fq "Metal Shader Validation: enabled (MTL_SHADER_VALIDATION=1)" \
    || fail "preflight did not record Shader Validation enabled"
[ "$(settings_fingerprint)" = "$before" ] || fail "preflight changed persistent runtime settings"

cap_output=$(
    env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
        METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
        METALLUM_L2_TIMING_DETAIL=1 \
        bash "$RUNNER" --spatial-fi-validation --spatial-source-cap-fps 40 \
        --route "$STATIC_ROUTE" --preflight-only --label spatial-fi-source-cap-contract 2>&1
) || fail "40 FPS source-cap preflight rejected the isolated profile override"
printf '%s\n' "$cap_output"
printf '%s\n' "$cap_output" | grep -Fq \
    "settings: fi-hdr-spatial-balanced-120-source-cap-40-v1" \
    || fail "source-cap profile did not preserve Spatial FI settings identity"
printf '%s\n' "$cap_output" | grep -Fq "pacing: VSync on, maxFps=40" \
    || fail "source-cap preflight did not set the requested source rate"
printf '%s\n' "$cap_output" | grep -Fq "source-cap diagnostic: maxFps=40" \
    || fail "source-cap override was not identified as diagnostic"
[ "$(settings_fingerprint)" = "$before" ] \
    || fail "source-cap preflight did not restore persistent runtime settings"

for sss_mode in off on; do
    sss_output=$(
        env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
            METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
            METALLUM_L2_TIMING_DETAIL=0 \
            bash "$RUNNER" --spatial-fi-validation --spatial-source-cap-fps 40 \
            --thin-sss "$sss_mode" --capture-reference --route "$STATIC_ROUTE" \
            --preflight-only --label "thin-sss-${sss_mode}-contract" 2>&1
    ) || fail "Thin SSS $sss_mode preflight rejected its guarded visual fixture profile"
    printf '%s\n' "$sss_output"
    printf '%s\n' "$sss_output" | grep -Fq \
        "Thin Material SSS: $sss_mode (temporary; byte restore enabled)" \
        || fail "Thin SSS $sss_mode profile was not identified as temporary"
    printf '%s\n' "$sss_output" | grep -Fq \
        "FI cadence: diagnostic only for this non-attested visual capture; transport checks remain active" \
        || fail "Thin SSS $sss_mode profile did not identify its visual-only cadence policy"
    [ "$(settings_fingerprint)" = "$before" ] \
        || fail "Thin SSS $sss_mode preflight did not restore persistent runtime settings"
done

control_output=$(
    env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
        METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
        METALLUM_L2_TIMING_DETAIL=0 \
        bash "$RUNNER" --spatial-upscale-control --spatial-source-cap-fps 50 \
        --route "$ROUTE" --preflight-only --label spatial-upscale-control-contract 2>&1
) || fail "50 FPS fixed Spatial upscale control preflight rejected the matched profile"
printf '%s\n' "$control_output"
printf '%s\n' "$control_output" | grep -Fq \
    "settings: fi-hdr-spatial-fixed-half-no-fi-cap-50-v1" \
    || fail "control profile did not retain the Spatial 50% settings identity"
printf '%s\n' "$control_output" | grep -Fq "pacing: VSync on, maxFps=50" \
    || fail "control preflight did not preserve VSync and the requested source cap"
printf '%s\n' "$control_output" | grep -Fq \
    "fixed Spatial 50% upscale control; frame interpolation disabled" \
    || fail "control preflight did not clearly identify the no-FI control path"
printf '%s\n' "$control_output" | grep -Fq "source-cap diagnostic: maxFps=50" \
    || fail "control preflight did not identify its temporary source cap"
[ "$(settings_fingerprint)" = "$before" ] \
    || fail "control preflight did not restore persistent runtime settings"

for cap in 36 40; do
    control_cap_output=$(
        env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
            METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
            METALLUM_L2_TIMING_DETAIL=0 \
            bash "$RUNNER" --spatial-upscale-control --spatial-source-cap-fps "$cap" \
            --route "$ROUTE" --preflight-only --label "spatial-upscale-control-cap-${cap}-contract" 2>&1
    ) || fail "$cap FPS fixed Spatial upscale control preflight rejected the requested cap"
    printf '%s\n' "$control_cap_output"
    printf '%s\n' "$control_cap_output" | grep -Fq \
        "settings: fi-hdr-spatial-fixed-half-no-fi-cap-${cap}-v1" \
        || fail "$cap FPS control profile did not preserve fixed Spatial 50% identity"
    printf '%s\n' "$control_cap_output" | grep -Fq "pacing: VSync on, maxFps=$cap" \
        || fail "$cap FPS control preflight did not set the requested source cap"
    [ "$(settings_fingerprint)" = "$before" ] \
        || fail "$cap FPS control preflight did not restore persistent runtime settings"
done

for fi_mode in on off; do
    smoke_output=$(
        env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
            METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=300 \
            METALLUM_L2_TIMING_DETAIL=0 \
            bash "$RUNNER" --spatial-fi-production-smoke "$fi_mode" \
            --spatial-source-cap-fps 50 --preflight-only \
            --label "spatial-fi-production-smoke-${fi_mode}-contract" 2>&1
    ) || fail "$fi_mode ordinary-client production-smoke preflight rejected its profile"
    printf '%s\n' "$smoke_output"
    printf '%s\n' "$smoke_output" | grep -Fq \
        "settings: fi-hdr-spatial-production-smoke-${fi_mode}-cap-50-v1" \
        || fail "$fi_mode smoke profile identity did not include its FI state and cap"
    printf '%s\n' "$smoke_output" | grep -Fq "pacing: VSync on, maxFps=50" \
        || fail "$fi_mode smoke preflight did not preserve VSync and cap"
    printf '%s\n' "$smoke_output" | grep -Fq \
        "launch: ordinary client, no benchmark controller, Night Stability workload, or GPU timing" \
        || fail "$fi_mode smoke did not identify the non-instrumented production launch"
    [ "$(settings_fingerprint)" = "$before" ] \
        || fail "$fi_mode smoke preflight did not restore persistent runtime settings"
done

sequence_output=$(
    env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
        METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=1800 \
        METALLUM_L2_NIGHT_STABILITY_PROFILE=static \
        bash "$RUNNER" --spatial-fi-validation \
        --spatial-source-cap-sequence 40,50,60,45,34,45 \
        --route "$ROUTE" --preflight-only --label spatial-fi-cap-sequence-contract 2>&1
) || fail "cap-sequence preflight rejected the six-phase Spatial FI profile"
printf '%s\n' "$sequence_output"
printf '%s\n' "$sequence_output" | grep -Fq "pacing: VSync on, maxFps=40" \
    || fail "cap-sequence preflight did not start from its first requested cap"
printf '%s\n' "$sequence_output" | grep -Fq \
    "source-cap sequence diagnostic: 40,50,60,45,34,45 FPS, 300 successfully presented sources per phase; measurement=1800 frames" \
    || fail "cap-sequence preflight did not report its frame-aligned phases"
printf '%s\n' "$sequence_output" | grep -Fq "frames: 300 warmup + 1800 measurement" \
    || fail "cap-sequence preflight did not size the one-session measurement window"
[ "$(settings_fingerprint)" = "$before" ] \
    || fail "cap-sequence preflight did not restore persistent runtime settings"

control_sequence_output=$(
    env METALLUM_L2_WIDTH=1920 METALLUM_L2_HEIGHT=1200 METALLUM_L2_REFRESH_HZ=120 \
        METALLUM_L2_WARMUP_FRAMES=300 METALLUM_L2_MEASURE_FRAMES=1200 \
        METALLUM_L2_NIGHT_STABILITY_PROFILE=static \
        bash "$RUNNER" --spatial-upscale-control \
        --spatial-source-cap-sequence 40,35,36,40 \
        --route "$ROUTE" --preflight-only --label spatial-control-cap-sequence-contract 2>&1
) || fail "no-FI control cap-sequence preflight rejected the recovery profile"
printf '%s\n' "$control_sequence_output"
printf '%s\n' "$control_sequence_output" | grep -Fq \
    "settings: fi-hdr-spatial-fixed-half-no-fi-cap-40-v1" \
    || fail "no-FI control sequence did not start at the requested cap"
printf '%s\n' "$control_sequence_output" | grep -Fq "pacing: VSync on, maxFps=40" \
    || fail "no-FI control sequence did not set its first source cap"
printf '%s\n' "$control_sequence_output" | grep -Fq \
    "source-cap sequence diagnostic: 40,35,36,40 FPS, 300 successfully presented sources per phase; measurement=1200 frames" \
    || fail "no-FI control sequence did not report all four frame-aligned phases"
printf '%s\n' "$control_sequence_output" | grep -Fq \
    "fixed Spatial 50% upscale control; frame interpolation disabled" \
    || fail "sequence preflight did not keep FI disabled in the control"
printf '%s\n' "$control_sequence_output" | grep -Fq \
    "route: hdrtest-spatial-fi-motion-v1" \
    || fail "no-FI control sequence did not use the matched camera-motion route"
[ "$(settings_fingerprint)" = "$before" ] \
    || fail "no-FI control cap-sequence preflight did not restore persistent runtime settings"

echo "Spatial FI runner contract passed"
