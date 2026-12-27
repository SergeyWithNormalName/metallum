"""Host-independent launcher safety tests. No game, Gradle or live profile."""
import contextlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / "scripts"), str(ROOT / "tools/visual_qa")]
import agent
import agent_scratch
import compare
import check_staged_fixture as staged
import room
import profile_jar
import native_contract as native
import install_macluma


class AgentWorkflowTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)

    def test_macos_compiler_temp_alias(self):
        job = self.base / "Проект с пробелами"
        job.mkdir()
        with patch.object(sys, "platform", "darwin"):
            with agent_scratch.compiler_temp_path(job) as tmp:
                self.assertTrue(str(tmp).isascii())
                self.assertTrue(tmp.samefile(job))
                (tmp / "output").write_text("evidence")
            self.assertFalse(tmp.is_symlink())
            self.assertEqual("evidence", (job / "output").read_text())
            ascii_job = Path("/tmp/normal-project")
            with agent_scratch.compiler_temp_path(ascii_job) as tmp:
                self.assertEqual(ascii_job, tmp)

    def test_plans(self):
        gradle = (ROOT / "build.gradle").read_text()
        for target in agent.TARGETS:
            cmd = agent.test_command(target, agent.SUITES)
            self.assertIn("--offline", cmd)
            if target == "26.2":
                self.assertEqual("./gradlew", cmd[0])
                self.assertIn("-PmetallumSkipRootJar", cmd)
            else:
                self.assertEqual(["./compile.command", "--minecraft", target, "--no-install"], cmd[:4])
            for tasks in agent.SUITES.values():
                for task in tasks:
                    self.assertIn(task, gradle)
                    self.assertEqual(1, cmd.count(task))

    def test_native_ownership(self):
        file = self.base / native.NATIVE / "Test.swift"
        bridge = self.base / native.BRIDGE
        counters = self.base / native.COUNTERS
        telemetry = self.base / native.TELEMETRY
        for path in (file, bridge, counters, telemetry):
            path.parent.mkdir(parents=True, exist_ok=True)
        counters.write_text("FI_TRANSPORT_ZERO = 0; FI_TRANSPORT_COUNTER_COUNT = 1;")
        telemetry.write_text("func metallum_frame_interpolation_telemetry_counter_v1() {\ncase 0: break\ndefault: break\n}")
        bridge.write_text('fn = downcall(lookup, "test_v1", FunctionDescriptor.ofVoid());')
        file.write_text('@_cdecl("test_v1")\n')
        self.assertEqual(native.scan(self.base)[2], 1)
        for body, message in (("", "missing Swift export"), (file.read_text() * 2, "Duplicate"),
                              ("let owner: MetallumFrameInterpolationCoordinator", "outside")):
            file.write_text(body)
            with self.assertRaisesRegex(ValueError, message):
                native.scan(self.base)
        with self.assertRaisesRegex(ValueError, "selector"):
            native.verify_counters(counters.read_text(), telemetry.read_text().replace("case 0", "case 1"))

    def test_smoke_uses_the_official_launcher(self):
        args = ["agent.py", "smoke", "--preflight-only"]
        with patch.object(sys, "argv", args), patch.dict(agent.os.environ, {}, clear=False), \
                patch.object(agent.os, "chdir"), patch.object(agent.os, "execv") as run, \
                patch.object(agent.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "/java")):
            agent.main()
            command, flags = run.call_args.args
            self.assertEqual(command, "scripts/run_metal_benchmark.sh")
            self.assertIn("--preflight-only", flags)
            self.assertIn("--spatial-upscale-control", flags)
            self.assertEqual("static", agent.os.environ["METALLUM_L2_NIGHT_STABILITY_PROFILE"])
            self.assertEqual("600", agent.os.environ["METALLUM_L2_MEASURE_FRAMES"])

    def test_wrapper(self):
        # A tiny disposable project catches install side effects and patch ordering.
        base = self.base
        shutil.copy(ROOT / "compile.command", base)
        for folder in ("src", "gradle", "docs", "tools", "config", "benchmark", "scripts"):
            (base / folder).mkdir()
        for name in ("build.gradle", "settings.gradle", "gradlew.bat", ".gitignore", "LICENSE",
                     "NOTICE", "THANKS.md", "docs/GI_G4.md", "docs/GI_G5.md", "docs/GI_G6.md",
                     "docs/GI_VISUAL_PROBE.md"):
            (base / name).touch()
        (base / "gradle.properties").write_text("mod_version=test\n")
        (base / "src/version").write_text("26.2\n")
        (base / "HDRMetal.jar").write_text("keep")
        for minor in (3, 4):
            (base / f"gradle/minecraft-26.{minor}.patch").write_text(
                f"--- a/src/version\n+++ b/src/version\n@@ -1 +1 @@\n-26.{minor-1}\n+26.{minor}\n")
        (base / "gradlew").write_text("""#!/bin/bash
set -eu
cd "$2"
mkdir -p build/libs
touch "build/libs/macluma-mc$(cat src/version)-test.jar"
""")
        (base / "gradlew").chmod(0o755)

        def run(*args):
            return subprocess.run(["bash", "./compile.command", *args], cwd=base, capture_output=True)

        self.assertEqual(0, run("--check-ports").returncode)
        self.assertFalse((base / "build/libs").exists())
        self.assertEqual(2, run("--offline", "--no-install").returncode)
        self.assertEqual(2, run("--minecraft", "26.5").returncode)
        for target in agent.TARGETS:
            result = run("--no-install", "--minecraft", target, "--offline")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertTrue((base / f"build/libs/macluma-mc{target}-test.jar").is_file())
        self.assertEqual("keep", (base / "HDRMetal.jar").read_text())
        self.assertFalse((base / "run").exists())
        self.assertEqual(["libs"], [p.name for p in (base / "build").iterdir()])

    def test_private_snapshot(self):
        world = self.base / "run/private"
        players = world / "players/data"
        players.mkdir(parents=True)
        (players / "one.dat").touch()
        (world / "level.dat").touch()
        with patch.object(room, "ROOT", self.base):
            room.check_world(world)
            (self.base / "level.dat").touch()
            with self.assertRaisesRegex(SystemExit, "private snapshot"):
                room.check_world(self.base)
            (world / "alias").symlink_to(self.base)
            with self.assertRaisesRegex(SystemExit, "symlink"):
                room.check_world(world)

    def test_room_discards_only_the_original_copy(self):
        source = self.base / "original"
        source.mkdir()
        (source / "level.dat").write_text("original world")
        case = self.base / "case"
        clone = case / "game/saves/QA"
        clone.mkdir(parents=True)
        (clone / "level.dat").write_text("probe world")
        shots = case / "game/screenshots"
        shots.mkdir()
        (shots / "closed.png").write_bytes(b"evidence")
        staged = clone.lstat()
        clone.rename(clone.with_name("previous"))
        clone.symlink_to(source, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "Retaining"):
            room.discard_world_copy(clone, staged, source)
        clone.unlink()
        clone.with_name("previous").rename(clone)
        room.discard_world_copy(clone, staged, source)
        self.assertFalse(clone.exists())
        self.assertEqual("original world", (source / "level.dat").read_text())
        self.assertEqual(b"evidence", (shots / "closed.png").read_bytes())

    def test_room_space_check_stops_before_launch(self):
        args = ["agent.py", "room", "--world", "unused", "--jar", "unused"]
        with patch.object(sys, "argv", args), patch.object(agent, "check_space", return_value=False), \
                patch.object(agent.subprocess, "run") as run:
            self.assertEqual(75, agent.main())
            run.assert_not_called()

    def test_staged_settings_failure_keeps_originals(self):
        route = self.base / "benchmark/routes/hdrtest-static-v1.json"
        route.parent.mkdir(parents=True)
        route.write_text('{"fixture":{"sha256":"test"}}')
        run = self.base / "run"
        (run / "config").mkdir(parents=True)
        files = [run / "options.txt", *(run / "config" / f"metallum-{name}.properties"
                 for name in ("hdr", "metalfx", "renderer", "metalfx-temporal"))]
        for path in files:
            path.write_text("original")

        def fail(spec, *copies):
            for path in copies:
                path.write_text("changed")
            raise ValueError("invalid settings")

        with patch.object(staged.fixture, "route_values"), patch.object(staged.fixture, "verify_fixture"), \
                patch.object(staged.fixture, "apply_runtime_settings", fail), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(ValueError, "invalid settings"):
                staged.check(self.base)
        self.assertTrue(all(path.read_text() == "original" for path in files))

    def test_renderer_must_stay_active(self):
        fallback = "Renderer generation request resolved with fallback"
        mode = "Renderer generation admitted: contract=METALLUM, lighting=ADVANCED, upscale=SPATIAL"
        lines = [fallback, mode, "ROOM_SETTINGS A", "ROOM_DONE"]
        self.assertIn("SPATIAL", room.active_renderer(lines))
        for event in (fallback, mode.replace("SPATIAL", "NATIVE")):
            with self.assertRaises(ValueError):
                room.active_renderer(lines[:-1] + [event, "ROOM_DONE"])
        with self.assertRaises(ValueError):
            room.active_renderer([mode, fallback, "ROOM_SETTINGS A", "ROOM_DONE"])

    def test_profile_checks_actual_bytes_and_mod_id(self):
        mods = self.base / "mods"
        mods.mkdir()
        candidate = self.base / "build.jar"
        live = mods / "renamed.jar"

        def write(path, payload, version="=26.4"):
            with zipfile.ZipFile(path, "w") as jar:
                jar.writestr("fabric.mod.json", json.dumps(
                    {"id": "metallum", "version": "1.0.0", "depends": {"minecraft": version}}))
                jar.writestr("shader", payload)

        write(candidate, "new")
        with self.assertRaisesRegex(ValueError, "exactly one"):
            profile_jar.verify(candidate, mods)
        write(live, "old")
        with contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(ValueError, "DIFFERENT"):
                profile_jar.verify(candidate, mods)
            shutil.copyfile(candidate, live)
            profile_jar.verify(candidate, mods)
        shutil.copyfile(candidate, mods / "duplicate.jar")
        with self.assertRaisesRegex(ValueError, "exactly one"):
            profile_jar.verify(candidate, mods)
        write(candidate, "other", "=26.2")
        with self.assertRaisesRegex(ValueError, "26.4"):
            profile_jar.verify(candidate, mods)
        for depends in (None, [], "=26.4"):
            with self.subTest(depends=depends):
                with zipfile.ZipFile(candidate, "w") as jar:
                    jar.writestr("fabric.mod.json", json.dumps({"id": "metallum", "depends": depends}))
                with self.assertRaisesRegex(ValueError, "26.4"):
                    profile_jar.verify(candidate, mods)

    @staticmethod
    def write_mod(path, data, target="26.4", mod_id="metallum", runtime=True):
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("fabric.mod.json", json.dumps(
                {"id": mod_id, "version": "1.0.0", "depends": {"minecraft": "=" + target}}))
            jar.writestr("payload", data)
            if runtime:
                jar.writestr("com/metallum/client/metal/render/MetalBackend.class", bytes.fromhex("cafebabe"))
                jar.writestr("natives/macos/libmetallum.dylib", bytes.fromhex("cffaedfe0c0000010000000006000000"))
                jar.writestr("natives/macos/metallum.metallib", b"MTLB")

    def test_install_rejects_metadata_only_jar_before_touching_profile(self):
        mods = self.base / "mods"
        mods.mkdir()
        candidate = self.base / "macluma-mc26.4-1.0.0.jar"
        self.write_mod(candidate, "metadata only", runtime=False)
        destination = mods / candidate.name
        self.write_mod(destination, "old")
        original = destination.read_bytes()
        with self.assertRaisesRegex(ValueError, "Incomplete MacLuma renderer"):
            install_macluma.install(candidate, "26.4", self.base)
        self.assertEqual(original, destination.read_bytes())
        self.assertFalse((self.base / ".metallum-backups").exists())

    def test_install_updates_only_the_selected_fabric_mod(self):
        for target, folder in (("26.2", ".minecraft"), ("26.4", "minecraft")):
            profile = self.base / "Library/Application Support/ElyPrismLauncher/instances" / (target + " Metal") / folder
            mods = profile / "mods"
            mods.mkdir(parents=True)
            candidate = self.base / f"macluma-mc{target}-1.0.0.jar"
            self.write_mod(candidate, "new", target)
            destination = mods / candidate.name
            renamed = mods / "Old MacLuma.jar"
            other = mods / f"macluma-mc{target}-unrelated.jar"
            self.write_mod(destination, "old", target)
            self.write_mod(renamed, "legacy", target)
            self.write_mod(other, "keep", target, "another_mod")
            originals = {p.name: p.read_bytes() for p in (destination, renamed)}
            untouched = other.read_bytes()
            for _ in range(2):
                subprocess.run(["bash", ROOT / f"scripts/install-{target}.sh", candidate], check=True,
                               env=dict(os.environ, HOME=str(self.base)), cwd=self.base, capture_output=True)
                self.assertEqual(candidate.read_bytes(), destination.read_bytes())
                self.assertEqual(untouched, other.read_bytes())
                self.assertFalse(renamed.exists())
                backups = list((profile / ".metallum-backups").iterdir())
                self.assertEqual(1, len(backups))
                self.assertEqual(originals, {p.name: p.read_bytes() for p in backups[0].iterdir()})

    def test_install_rejects_wrong_identity_and_preserves_collisions(self):
        mods = self.base / "mods"
        mods.mkdir()
        candidate = self.base / "macluma-mc26.4-1.0.0.jar"
        destination = mods / candidate.name
        self.write_mod(destination, "unchanged", mod_id="another_mod")
        original = destination.read_bytes()
        for target, mod_id in (("26.4", "other"), ("26.2", "metallum"), ("26.4", "metallum")):
            self.write_mod(candidate, "candidate", target, mod_id)
            with self.assertRaises(ValueError):
                install_macluma.install(candidate, "26.4", self.base)
            self.assertEqual(original, destination.read_bytes())
        self.assertFalse((self.base / ".metallum-backups").exists())

    def test_install_rolls_back_failed_final_check(self):
        mods = self.base / "mods"
        mods.mkdir()
        candidate = self.base / "macluma-mc26.4-1.0.0.jar"
        self.write_mod(candidate, "new")
        self.write_mod(mods / "renamed.jar", "legacy")
        for had_destination in (False, True):
            if had_destination:
                self.write_mod(mods / candidate.name, "old")
            original = {p: p.read_bytes() for p in mods.iterdir()}
            with patch.object(install_macluma, "installed_jars", side_effect=[list(original), []]), \
                    contextlib.redirect_stdout(io.StringIO()), self.assertRaisesRegex(OSError, "verification"):
                install_macluma.install(candidate, "26.4", self.base)
            self.assertEqual(original, {p: p.read_bytes() for p in mods.iterdir()})

    def test_saved_room_arguments(self):
        for args in (["--wall", "1", "2", "3"], ["--wall", "1", "2", "3", "--torch", "3", "4", "5",
                                                "--ticks", "24000"]):
            result = subprocess.run([sys.executable, ROOT / "scripts/agent.py", "room",
                                     "--world", "unused", "--jar", "unused", *args], capture_output=True)
            self.assertEqual(2, result.returncode)
            self.assertIn(b"Use --wall", result.stderr)

    def test_torch_controls_include_early_frames(self):
        self.assertEqual(room.shot_keys({}), room.SHOTS)
        values = {name: [80, 60, 30] for name in room.shot_keys({"scene": [0] * 7})}
        values.update({"unlit": [20, 20, 20], "open-unlit": [50, 40, 35]})
        compare.check_torch(values, 30)
        for name in ("open", "opening", "closed", "closing", "restored"):
            previous = values[name]
            values[name] = [55 if name.startswith("open") else 25, 40, 40]
            with self.assertRaisesRegex(ValueError, name):
                compare.check_torch(values, 30)
            values[name] = previous

    def test_exclusive_display(self):
        event = "INFO ROOM_FULLSCREEN exclusive display=1 framebuffer=3024x1964"
        self.assertEqual(dict(display=1, width=3024, height=1964), room.fullscreen_evidence([event]))
        for lines in ([], [event, event], [event.replace("exclusive", "desktop")],
                      [event.replace("3024", "0")], [event.replace("display=1", "display=0")]):
            with self.assertRaisesRegex(ValueError, "exclusive"):
                room.fullscreen_evidence(lines)

    def test_comparison(self):
        from PIL import Image
        case = self.base
        (case / "console.log").write_text(
            "Renderer generation admitted: contract=METALLUM, lighting=ADVANCED, output=HDR\n"
            "ROOM_SETTINGS A\nROOM_DONE\n")
        shots = case / "game/screenshots"
        shots.mkdir(parents=True)
        manifest = dict(inputs={k:"a" for k in ("world", "options", "classpath", "macluma.jar", "room-qa.jar")},
                        settings="A", shots={})
        for i, key in enumerate(room.SHOTS):
            file = shots / (key + ".png")
            Image.new("RGB", (100, 100), (i, 20, 30)).save(file)
            manifest["shots"][key] = room.digest(file)

        def read():
            (case / "capture.json").write_text(json.dumps(manifest))
            return compare.read_capture(case)

        read()  # Archived case with no display event.
        event = "ROOM_FULLSCREEN exclusive display=1 framebuffer=100x100"
        log = case / "console.log"
        log.write_text(event + "\n" + log.read_text())
        with self.assertRaisesRegex(ValueError, "Fullscreen evidence"):
            read()
        manifest["inputs"]["fullscreen"] = room.fullscreen_evidence([event])
        before = read()
        log.write_text(log.read_text().replace("100x100", "100x99"))
        manifest["inputs"]["fullscreen"]["height"] = 99
        with self.assertRaisesRegex(ValueError, "Capture dimensions"):
            read()
        log.write_text(log.read_text().replace("100x99", "100x100"))
        manifest["inputs"]["fullscreen"]["height"] = 100
        read()
        with self.assertRaisesRegex(ValueError, "non-empty"):
            compare.read_capture(case, (.5, 0, .5, .5))
        with self.assertRaisesRegex(ValueError, "non-empty"):
            compare.read_capture(case, (-.5, 0, 1, 1))
        manifest["inputs"]["macluma.jar"] = "b"
        with contextlib.redirect_stdout(io.StringIO()):
            compare.compare(before, read())
        manifest["settings"] = "B"
        with self.assertRaisesRegex(ValueError, "Unmatched"):
            compare.compare(before, read())
        manifest["settings"] = "A"
        manifest["inputs"]["world"] = "b"
        with self.assertRaisesRegex(ValueError, "Unmatched"):
            compare.compare(before, read())
        (shots / "open.png").write_bytes(b"tampered")
        with self.assertRaisesRegex(ValueError, "Changed capture"):
            read()


if __name__ == "__main__":
    unittest.main()
