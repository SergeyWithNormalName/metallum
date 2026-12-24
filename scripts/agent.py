#!/usr/bin/env python3
"""Local MacLuma checks. No installation, publication or game launch by default."""
import argparse
import importlib.util
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys

from agent_scratch import check_space

ROOT = Path(__file__).resolve().parents[1]
TARGETS = ("26.2", "26.3", "26.4")
SUITES = {
    "lighting": ("advancedDirectLightingShaderUnitTest", "terrainVertexValidation", "localVoxelShadowUnitTest"),
    "reflections": ("geometryReflectionShaderUnitTest", "hybridWaterSsrValidation", "terrainVertexValidation"),
    "settings": ("graphicsPresetPolicyUnitTest", "sodiumConfigUnitTest", "styleEditorArchitectureUnitTest",
                 "visualStyleUnitTest", "atmosphereStyleUnitTest", "styleCustomizationRuntimeUnitTest"),
    "temporal": ("benchmarkWindowContractUnitTest", "drsScalingUnitTest", "temporalScalingUnitTest"),
    "native": ("nativeSourceContractTest", "frameStateAbiNativeValidation", "resourceBindingAbiNativeValidation",
               "frameGraphAbiNativeValidation", "frameInterpolationValidation"),
    "backend": ("nativeSourceContractTest", "rendererArchitectureUnitTest", "metalRuntimeUnitTest", "resourceBindingAbiNativeValidation"),
    "shaders": ("advancedDirectLightingShaderUnitTest", "geometryReflectionShaderUnitTest",
                "terrainVertexValidation", "hdrUnitTest"),
    "full": ("check",),
}
FIXTURE = ROOT / "run/benchmark-fixtures/hdrtest-static-v1/world"
LOCK = [sys.executable, "tools/metal_benchmark_lock.py"]


def doctor():
    subprocess.run(["git", "status", "-sb"], check=True)
    subprocess.run(["git", "worktree", "list", "--porcelain"], check=True)
    print(f"{platform.system()} {platform.machine()}, {shutil.disk_usage(ROOT).free / 2**30:.1f} GiB free")
    ok = sys.platform == "darwin" and platform.machine() == "arm64"
    for cmd in (["java", "-XshowSettings:properties", "-version"], ["xcrun", "--find", "metal"],
                ["xcrun", "--find", "swiftc"]):
        if not shutil.which(cmd[0]):
            print("Missing", cmd[0])
            ok = False
            continue
        result = subprocess.run(cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        lines = result.stdout.splitlines()
        if cmd[0] == "java":
            lines = [s.strip() for s in lines if "java.version =" in s or "os.arch =" in s]
            ok &= any(s.startswith("java.version = 25.") or s == "java.version = 25" for s in lines)
            ok &= "os.arch = aarch64" in lines
        print(cmd[0], *lines)
        ok &= result.returncode == 0
    for module in ("PIL", "numpy"):
        if importlib.util.find_spec(module) is None:
            print(f"Missing Python module {module} in {sys.executable}")
            ok = False
    for path in [ROOT / "gradlew", ROOT / "compile.command", FIXTURE / "level.dat",
                 ROOT / "run/options.txt", ROOT / "run/data/fabric_default_resource_packs.json",
                 *(ROOT / "run/config" / x for x in ("metallum-hdr.properties", "metallum-renderer.properties",
                     "metallum-metalfx.properties", "metallum-metalfx-temporal.properties",
                     "sodium-options.json", "sodium-mixins.properties"))]:
        if not path.is_file():
            print("Missing", path.relative_to(ROOT))
            ok = False
    print("Presence checks only. Use preflight to validate the benchmark fixture and settings.")
    return 0 if ok else 1


def test_command(target, suites):
    tasks = list(dict.fromkeys(task for suite in suites for task in SUITES[suite]))
    if target == "26.2":
        return ["./gradlew", "--offline", "--max-workers=3", "-PmetallumSkipRootJar", *tasks]
    return ["./compile.command", "--minecraft", target, "--no-install", "--offline", *tasks]


def main():
    os.chdir(ROOT)
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("doctor", help="Inspect Git, toolchain and required files")
    symbols = sub.add_parser("native", help="Verify 26.2 native ownership and locate a bridge symbol")
    symbols.add_argument("match", nargs="?", help="Part of the exported function name")
    sub.add_parser("ports", help="Apply both patches to a temporary source copy")
    sub.add_parser("fixture", help="Verify default world and staged settings on temporary copies")
    smoke = sub.add_parser("smoke", help="Run a fullscreen 26.2 static diagnostic on a disposable world")
    smoke.add_argument("--preflight-only", action="store_true", help="Check the temporary profile without launching")
    sub.add_parser("preflight", help="Official 26.2 default route, no client or timing")
    profile = sub.add_parser("profile", help="Compare a tested JAR with 26.4 Metal on disk, without installing")
    profile.add_argument("--jar", required=True)
    shaders = sub.add_parser("shader-diff", help="Load two trusted local JARs and compare generated lighting GLSL")
    shaders.add_argument("before", type=Path)
    shaders.add_argument("after", type=Path)
    test = sub.add_parser("test", help="Run focused offline Gradle tasks without installing")
    test.add_argument("suites", choices=SUITES, nargs="+")
    test.add_argument("--target", choices=TARGETS, default="26.2")
    test.add_argument("--plan", action="store_true", help="Only print the command")
    room = sub.add_parser("room", help="Launch 26.4 in a disposable copy for torch and skylight captures")
    room.add_argument("--world", required=True)
    room.add_argument("--jar", required=True)
    room.add_argument("--keep-world-copy", action="store_true", help="Keep the disposable QA world after capture")
    room.add_argument("--wall", nargs=3, type=int, metavar=("X", "Y", "Z"), help="Iron block to toggle at saved pose")
    room.add_argument("--torch", nargs=3, type=int, metavar=("X", "Y", "Z"), help="Existing torch for --wall")
    room.add_argument("--ticks", type=int, help="Fixed time of day for --wall (0..23999)")
    diff = sub.add_parser("compare", help="Compare two room capture directories using Pillow")
    diff.add_argument("before")
    diff.add_argument("after")
    diff.add_argument("--roi", nargs=4, type=float, metavar=("LEFT", "TOP", "RIGHT", "BOTTOM"),
                      help="Normalized sample rectangle, each coordinate from 0 to 1")
    diff.add_argument("--min-red", type=int, help="Require this candidate torch delta in red (1..255) for each lit view")
    args = parser.parse_args()
    if args.action == "room":
        scene = [args.wall, args.torch, args.ticks]
        if any(x is not None for x in scene) and (None in scene or not 0 <= args.ticks < 24000):
            parser.error("Use --wall X Y Z, --torch X Y Z and --ticks 0..23999 together")
        if not check_space(ROOT, 0):
            return 75
    if args.action == "test" and args.plan:
        print(*test_command(args.target, args.suites))
        return 0
    if args.action in ("test", "room", "doctor", "preflight", "smoke", "shader-diff") and Path("/usr/libexec/java_home").exists():
        java = subprocess.run(["/usr/libexec/java_home", "-F", "-v", "25"], text=True, stdout=subprocess.PIPE)
        if java.returncode:
            parser.error("Install an ARM64 JDK 25 before running this command")
        home = java.stdout.strip()
        os.environ.update(JAVA_HOME=home, PATH=home + "/bin:" + os.environ["PATH"])
    if args.action == "doctor":
        return doctor()
    if args.action == "shader-diff":
        for path in (args.before, args.after):
            if not path.is_file() or path.suffix != ".jar":
                parser.error(f"Expected a trusted local JAR file: {path}")
        java = shutil.which("java")
        if not java:
            parser.error("shader-diff requires JDK 25")
        cmd = [java, "tools/visual_qa/CompareLighting.java", str(args.before.resolve()), str(args.after.resolve())]
    elif args.action == "native":
        cmd = [sys.executable, "-B", "tools/native_contract.py"]
        if args.match:
            cmd.append(args.match)
    elif args.action == "ports":
        cmd = ["./compile.command", "--check-ports"]
    elif args.action == "profile":
        cmd = [sys.executable, "-B", "tools/visual_qa/profile_jar.py", args.jar]
    elif args.action == "fixture":
        cmd = LOCK + [sys.executable, "-B", "tools/check_staged_fixture.py"]
    elif args.action == "smoke":
        # Keep the official launcher's lock, fixture verification, options backup and cleanup.
        os.environ.update(METALLUM_L2_NIGHT_STABILITY_PROFILE="static",
                          METALLUM_L2_WARMUP_FRAMES="600", METALLUM_L2_MEASURE_FRAMES="600")
        cmd = ["scripts/run_metal_benchmark.sh", "--spatial-upscale-control",
               "--route", "benchmark/routes/hdrtest-static-v1.json", "--label", "agent-display",
               "--no-capture-reference"]
        if args.preflight_only:
            cmd.append("--preflight-only")
    elif args.action == "preflight":
        cmd = ["scripts/run_metal_benchmark.sh", "--preflight-only", "--route",
               "benchmark/routes/hdrtest-static-v1.json", "--settings", "benchmark/settings/native-hdr-fancy-v1.json"]
    elif args.action == "test":
        cmd = LOCK + test_command(args.target, args.suites)
    elif args.action == "room":
        cmd = LOCK + [sys.executable, "-B", "tools/visual_qa/room.py",
                      "--jar", args.jar, "--world", args.world]
        if args.wall:
            cmd += ["--scene", *map(str, [*args.wall, *args.torch, args.ticks])]
        if args.keep_world_copy:
            cmd.append("--keep-world-copy")
    else:
        cmd = [sys.executable, "-B", "tools/visual_qa/compare.py", args.before, args.after]
        if args.roi:
            cmd += ["--roi", *map(str, args.roi)]
        if args.min_red is not None:
            cmd += ["--min-red", str(args.min_red)]
    os.environ.pop("METALLUM_BENCHMARK_LOCK_HELD", None)
    os.execv(cmd[0], cmd)


if __name__ == "__main__":
    sys.exit(main())
