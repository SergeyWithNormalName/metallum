#!/usr/bin/env python3
"""26.4 Metal visual regression probe. Run through scripts/agent.py room."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PRISM = Path.home() / "Library/Application Support/ElyPrismLauncher"
LIVE = PRISM / "instances/26.4 Metal/minecraft"
SHOTS = ("closed", "open", "restored", "unlit", "open-unlit")


def shot_keys(inputs):
    return SHOTS + (("opening", "closing") if "scene" in inputs else ())


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def snapshot_digest(folder):
    fingerprint = hashlib.sha256()
    for path in sorted(folder.rglob("*")):
        if path.is_file():
            fingerprint.update(path.relative_to(folder).as_posix().encode() + b"\0")
            fingerprint.update(bytes.fromhex(digest(path)))
    return fingerprint.hexdigest()


def one(folder, pattern):
    paths = list(folder.glob(pattern))
    if len(paths) != 1:
        raise SystemExit(f"Expected exactly one {pattern} in {folder}, found {len(paths)}")
    return paths[0]


def classpath():
    # Reconstruct this port's local runtime without launcher credentials or account files.
    packs = json.loads((LIVE.parent / "mmc-pack.json").read_text())["components"]
    versions = {p["uid"]: p.get("version") for p in packs}
    if versions.get("net.minecraft") != "26.4":
        raise SystemExit("Expected the 26.4 Metal instance")
    jars = []
    for uid in ("net.minecraft", "org.lwjgl3", "net.fabricmc.fabric-loader"):
        meta = json.loads((PRISM / "meta" / uid / (versions[uid] + ".json")).read_text())
        if uid == "net.minecraft":
            assets = meta["assetIndex"]["id"]
        for lib in meta["libraries"]:
            name = lib["name"]
            # Skip platform classifiers and select only Apple Silicon native artifacts.
            if name.count(":") != 2:
                continue
            group, artifact, version = name.split(":")
            if "-natives-" in artifact and not artifact.endswith("macos-arm64"):
                continue
            jars.append(PRISM / "libraries" / group.replace(".", "/") / artifact / version / f"{artifact}-{version}.jar")
    jars.append(Path.home()/".gradle/caches/fabric-loom/26.4/minecraft-client.jar")
    for jar in jars:
        if not jar.is_file():
            raise SystemExit(f"Missing cached dependency {jar}")
    return os.pathsep.join(map(str, jars)), assets


def prepare(game, world, artifact, cp):
    for part in ("saves", "config", "mods", "screenshots"):
        (game / part).mkdir(parents=True)
    config = game / "config"
    for pattern in ("metallum-*.properties", "sodium-options.json", "sodium-mixins.properties", "DistantHorizons.toml"):
        for path in (LIVE / "config").glob(pattern):
            shutil.copyfile(path, config / path.name)
    (config / "metallum-overlay.properties").write_text("overlay_mode=off\noverlay_fps=false\n"
        "overlay_frame_graphs=false\noverlay_frame_timings=false\noverlay_resolution=false\n")
    for pattern in ("sodium-*mc26.4*.jar", "fabric-api-*26.4*.jar", "DistantHorizons-*26.4*.jar"):
        shutil.copy(one(LIVE / "mods", pattern), game / "mods")
    shutil.copyfile(artifact, game / "mods/macluma.jar")
    # No server address, chat history, resource packs or live options written back.
    options = dict(line.split(":", 1) for line in (LIVE / "options.txt").read_text().splitlines() if ":" in line)
    options.update(lastServer="", fullscreen="true", exclusiveFullscreen="true", pauseOnLostFocus="false", resourcePacks='["vanilla"]',
                   incompatibleResourcePacks="[]", soundCategory_master="0.0", renderDistance="6")
    (game / "options.txt").write_text("".join(f"{k}:{v}\n" for k,v in options.items()))
    classes = game.parent / "classes"
    subprocess.run(["javac", "-proc:none", "-cp", cp + os.pathsep + str(artifact),
                    "-d", classes, HERE / "RoomMixin.java"], check=True)
    with zipfile.ZipFile(game / "mods/room-qa.jar", "w") as out:
        out.writestr(zipfile.ZipInfo("macluma/qa/RoomMixin.class"), (classes / "macluma/qa/RoomMixin.class").read_bytes())
        out.writestr(zipfile.ZipInfo("fabric.mod.json"), json.dumps(dict(schemaVersion=1, id="room_qa", version="1.0",
                                                      environment="client", mixins=["room.mixins.json"])))
        out.writestr(zipfile.ZipInfo("room.mixins.json"), json.dumps(dict(required=True, package="macluma.qa",
                         compatibilityLevel="JAVA_25", client=["RoomMixin"], injectors={"defaultRequire":1})))
    target = game / "saves/QA"
    subprocess.run(["/bin/cp", "-cR", world, target], check=True)
    if any(p.is_symlink() for p in target.rglob("*")):
        raise SystemExit("World clone contains a symlink")
    (game / ".disposable").touch()
    return one(target / "players/data", "*.dat").stem


def check_world(world):
    if ROOT / "run" not in world.parents or not (world / "level.dat").is_file():
        raise SystemExit("Expected a private snapshot under run/")
    if any(p.is_symlink() for p in world.rglob("*")):
        raise SystemExit("World snapshots may not contain symlinks")
    one(world / "players/data", "*.dat")


def fullscreen_evidence(lines):
    events = [line.split("ROOM_FULLSCREEN ", 1)[1] for line in lines if "ROOM_FULLSCREEN " in line]
    pattern = r"exclusive display=(-?[1-9]\d*) framebuffer=([1-9]\d*)x([1-9]\d*)"
    match = re.fullmatch(pattern, events[0]) if len(events) == 1 else None
    if not match:
        raise ValueError("Expected one exclusive fullscreen event with a live display and framebuffer")
    display, width, height = map(int, match.groups())
    return dict(display=display, width=width, height=height)


def active_renderer(lines):
    """Ignore bootstrap fallback, reject fallback or switches during the shots."""
    active = None
    capturing = False
    for line in lines:
        if "Renderer generation admitted: " in line:
            value = line.split("Renderer generation admitted: ", 1)[1]
            if capturing and value != active:
                raise ValueError("Renderer changed during the capture")
            active = value
        if "Renderer generation request resolved with fallback" in line:
            if capturing:
                raise ValueError("Renderer fell back during the capture")
            active = None
        if "ROOM_SETTINGS " in line:
            if not active or not active.startswith("contract=METALLUM, lighting=ADVANCED,"):
                raise ValueError("Expected advanced lighting when the shots started")
            capturing = True
        if "ROOM_DONE" in line and capturing:
            return active
    raise ValueError("Incomplete room capture")


def discard_world_copy(clone, staged, source):
    current = clone.lstat()
    if (not stat.S_ISDIR(current.st_mode) or (current.st_dev, current.st_ino) != (staged.st_dev, staged.st_ino)
            or not (source / "level.dat").is_file() or clone.resolve() == source
            or not shutil.rmtree.avoids_symlink_attacks):
        raise ValueError(f"Retaining a world copy that could not be safely verified: {clone}")
    shutil.rmtree(clone)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--world", type=Path, required=True, help="private, closed 26.4 overworld snapshot under run/")
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--scene", type=int, nargs=7)
    parser.add_argument("--keep-world-copy", action="store_true")
    args = parser.parse_args()
    if os.getenv("METALLUM_BENCHMARK_LOCK_HELD") != "1":
        parser.error("Use scripts/agent.py room")
    clients = subprocess.check_output(["ps", "-Ao", "comm=,args="], text=True)
    if any("java" in line.split()[0] and any(x in line for x in ("KnotClient", "devlaunchinjector.Main",
            "net.minecraft.client.main.Main")) for line in clients.splitlines() if line.split()):
        parser.error("Close Minecraft with save before running the probe")
    world = args.world.resolve(strict=True)
    artifact = args.jar.resolve(strict=True)
    check_world(world)
    with zipfile.ZipFile(artifact) as z:
        mod = json.loads(z.read("fabric.mod.json"))
        if mod["id"] != "metallum" or mod["depends"]["minecraft"] != "=26.4":
            parser.error("Expected a MacLuma 26.4 JAR")
    cp, assets = classpath()
    root = ROOT / "run/visual-qa"
    root.mkdir(exist_ok=True)
    if root.resolve() == world or world in root.resolve().parents:
        parser.error("Output nested in source")
    case = Path(tempfile.mkdtemp(dir=root, prefix="room-"))
    print(case, flush=True)
    game = case / "game"
    player = prepare(game, world, artifact, cp)
    clone = game / "saves/QA"
    staged = clone.lstat()
    cmd = ["java", "-XstartOnFirstThread", "-Xmx6G", "-XX:+UseZGC", "--enable-native-access=ALL-UNNAMED",
           "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED", f"-Dmacluma.qa.game={game}",
           "-cp", cp, "net.fabricmc.loader.impl.launch.knot.KnotClient", "--fullscreen", "--username", "MacLumaQA",
           "--uuid", player, "--version", "26.4", "--gameDir", game, "--assetsDir", PRISM/"assets",
           "--assetIndex", assets, "--accessToken", "0", "--versionType", "release", "--quickPlaySingleplayer", "QA"]
    if args.scene:
        cmd.insert(1, "-Dmacluma.qa.scene=" + ",".join(map(str, args.scene)))
    env = {k:v for k,v in os.environ.items() if not k.startswith(("METALLUM_", "MTL_"))
           and k not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")}
    inputs = {p.name:digest(p) for d in ("config","mods") for p in (game/d).iterdir() if p.is_file()}
    inputs.update(options=digest(game / "options.txt"), world=snapshot_digest(clone),
                  classpath=hashlib.sha256("".join(digest(Path(p)) for p in cp.split(os.pathsep)).encode()).hexdigest())
    if inputs["macluma.jar"] != digest(artifact):
        raise SystemExit("Artifact changed during staging")
    log = case / "console.log"
    with log.open("w") as stream:
        subprocess.run(cmd, cwd=game, env=env, stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=420)
    lines = log.read_text(errors="replace").splitlines()
    settings = [line.split("ROOM_SETTINGS ",1)[1] for line in lines if "ROOM_SETTINGS " in line]
    try:
        inputs["fullscreen"] = fullscreen_evidence(lines)
        if len(settings) != 1:
            raise ValueError("Incomplete probe")
        active_renderer(lines)
    except ValueError as error:
        raise SystemExit(f"{error}. Inspect {log}") from error
    if args.scene:
        inputs["scene"] = args.scene
    shots = {key:digest(game / "screenshots" / (key+".png")) for key in shot_keys(inputs)}
    (case / "capture.json").write_text(json.dumps(dict(settings=settings[0], inputs=inputs, shots=shots), indent=2))
    if not args.keep_world_copy:
        try:
            discard_world_copy(clone, staged, world)
        except (OSError, ValueError) as error:
            parser.exit(1, f"Capture evidence saved in {case}, but world cleanup stopped: {error}\n")
    print(settings[0], "Capture complete. Inspect images before drawing conclusions.")


if __name__ == "__main__":
    main()
