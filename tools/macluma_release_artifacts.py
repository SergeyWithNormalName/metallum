#!/usr/bin/env python3
"""Verify packaged MacLuma JARs and emit their source and artifact hashes."""

import argparse
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import re
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parent.parent
TARGET_DEPENDENCIES = {
    "26.4": {
        "minecraft": "=26.4", "fabricloader": ">=0.20.1",
        "fabric-renderer-api-v1": ">=18.0.1", "sodium": "=0.9.4+mc26.4",
    },
    "26.3": {"minecraft": "=26.3", "fabricloader": ">=0.20.1", "sodium": "=0.9.2+mc26.3"},
    "26.2": {"minecraft": "=26.2", "fabricloader": ">=0.19.2", "sodium": "=0.9.1+mc26.2"},
}
DYLIB = "natives/macos/libmetallum.dylib"
METALLIB = "natives/macos/metallum.metallib"
ARM64_MACH_O_HEADER = bytes.fromhex("cffaedfe0c000001")
MACH_O_DYLIB_TYPE = bytes.fromhex("06000000")
CLOUD_MESH_TARGETS = {"26.2", "26.4"}
CLOUD_MESH_MIXIN = "render.CloudRendererAppearanceMixin"


def verify_client(jar: ZipFile, metadata: dict) -> None:
    for key, value in {"name": "MacLuma", "environment": "client", "license": "MIT",
                       "icon": "assets/metallum/icon.png"}.items():
        if metadata.get(key) != value:
            raise ValueError(f"Expected Fabric {key} to be {value}")
    resources = ROOT / "src/main/resources"
    files = {"LICENSE_metallum": ROOT / "LICENSE", "META-INF/NOTICE": ROOT / "NOTICE",
             "META-INF/THANKS.md": ROOT / "THANKS.md"}
    panorama = "assets/minecraft/textures/gui/title/background"
    for asset in [metadata["icon"], *(f"{panorama}/panorama_{i}.png" for i in range(6))]:
        files[asset] = resources / asset
    for entry, source in files.items():
        if jar.read(entry) != source.read_bytes():
            raise ValueError(f"Stale packaged file: {entry}")
    for namespace in ("metallum", "metallum_reflections", "sodium"):
        folder = f"assets/{namespace}/lang"
        en, ru = (json.loads(jar.read(f"{folder}/{lang}.json")) for lang in ("en_us", "ru_ru"))
        if not en or en.keys() != ru.keys():
            raise ValueError(f"Inconsistent translations in {folder}")

    names = set(jar.namelist())
    # Swift looks up fallback kernels next to the extracted dylib. Both packaging
    # and the Java extraction list have to cover every built-in source file.
    builtins = (ROOT / "src/main/native/pipeline/BuiltinShaders.swift").read_text()
    sources = set(re.findall(r'case \.\w+: "(Metallum\w+\.metal)"', builtins))
    if not sources:
        raise ValueError("Could not identify built-in Metal fallback sources")
    loader = jar.read("com/metallum/client/metal/render/bridge/NativeLibraryResources.class")
    for name in sorted(sources | {"MetallumColorGradingCommon.metalh"}):
        path = f"natives/macos/shaders/{name}"
        if path not in names or ("/" + path).encode() not in loader:
            raise ValueError(f"Missing packaged or staged Metal fallback: {name}")
        if name.startswith("MetallumTerrain") and re.search(rb'^\s*#include\s+"', jar.read(path), re.M):
            raise ValueError(f"Unresolved local include in terrain fallback: {name}")

    def require_class(name: str) -> None:
        if name.replace(".", "/") + ".class" not in names:
            raise ValueError(f"Missing registered class: {name}")

    for entries in metadata["entrypoints"].values():
        for entry in entries:
            require_class(entry)
    for name in metadata["mixins"]:
        config = json.loads(jar.read(name))
        if "plugin" in config:
            require_class(config["plugin"])
        for group in ("client", "mixins"):
            for mixin in config.get(group, []):
                require_class(f"{config['package']}.{mixin}")


def verify_runtime(jar: ZipFile) -> tuple[bytes, bytes]:
    """Check the renderer payload without tying an older build to today's art or documentation."""
    try:
        backend = jar.read("com/metallum/client/metal/render/MetalBackend.class")
        dylib = jar.read(DYLIB)
        metallib = jar.read(METALLIB)
    except KeyError as error:
        raise ValueError(f"Incomplete MacLuma renderer: {error}") from error
    if not backend.startswith(bytes.fromhex("cafebabe")):
        raise ValueError("Missing MetalBackend class header")
    if not dylib.startswith(ARM64_MACH_O_HEADER) or dylib[12:16] != MACH_O_DYLIB_TYPE:
        raise ValueError("Missing a valid ARM64 Mach-O dylib header")
    if not metallib.startswith(b"MTLB"):
        raise ValueError("Missing the Metal library header")
    return dylib, metallib


def verify_jar(path: Path, version: str, target: str) -> dict:
    payload = path.read_bytes()
    with ZipFile(BytesIO(payload)) as jar:
        names = jar.namelist()
        if len(names) != len(set(names)):
            raise ValueError(f"{path.name} contains duplicate entries")
        invalid_entry = jar.testzip()
        if invalid_entry is not None:
            raise ValueError(f"{path.name} has a corrupt entry: {invalid_entry}")

        metadata = json.loads(jar.read("fabric.mod.json"))
        dependencies = {"java": ">=25", **TARGET_DEPENDENCIES[target]}
        if not isinstance(metadata, dict) or metadata.get("id") != "metallum" or metadata.get("version") != version:
            raise ValueError(f"{path.name} has an unexpected Fabric mod ID or version")
        actual_dependencies = metadata.get("depends")
        if not isinstance(actual_dependencies, dict):
            raise ValueError(f"{path.name} is missing Fabric dependencies")
        for name, expected in dependencies.items():
            if actual_dependencies.get(name) != expected:
                raise ValueError(f"{path.name} requires {name} {expected}")
        mixins = metadata.get("mixins", [])
        if "metallum.sodium.mixins.json" not in mixins or "metallum.vanilla.mixins.json" in mixins:
            raise ValueError(f"{path.name} does not register the required Sodium renderer integration")
        verify_client(jar, metadata)
        if target in CLOUD_MESH_TARGETS:
            cloud_config_name = "metallum.mixins.json"
            cloud_config = json.loads(jar.read(cloud_config_name))
            cloud_class = f"{cloud_config['package']}.{CLOUD_MESH_MIXIN}".replace(".", "/") + ".class"
            if (cloud_config_name not in mixins or CLOUD_MESH_MIXIN not in cloud_config["client"]
                    or cloud_class not in names):
                raise ValueError(f"{path.name} is missing the stepped cloud mesh integration")

        dylib, metallib = verify_runtime(jar)

    return {
        "file": path.name,
        "bytes": len(payload),
        "sha256": sha256(payload).hexdigest(),
        "depends": dependencies,
        "native_sha256": {
            DYLIB: sha256(dylib).hexdigest(),
            METALLIB: sha256(metallib).hexdigest(),
        },
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--source-sha256", help="source digest recorded before building")
    mode.add_argument("--verify-manifest", type=Path, help="compare downloaded JARs and checkout with build record")
    parser.add_argument("--artifacts-dir", type=Path, default=ROOT / "build/libs")
    args = parser.parse_args()
    try:
        observed_source = subprocess.check_output(
            [sys.executable, str(ROOT / "tools/metal_benchmark_fixture.py"), "source-digest", str(ROOT)],
            text=True,
        ).strip()
        if args.source_sha256 is not None and observed_source != args.source_sha256:
            raise ValueError("source changed after recording the pre-build digest")
        properties = (ROOT / "gradle.properties").read_text().splitlines()
        version = next(
            (line.removeprefix("mod_version=").strip() for line in properties if line.startswith("mod_version=")),
            "",
        )
        if not version:
            raise ValueError("gradle.properties is missing a nonempty mod_version")
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        dependencies_patch = ROOT / "gradle/minecraft-26.3.patch"
        result = {
            "git_revision": revision,
            "source_sha256": observed_source,
            "port_patch_sha256": sha256(dependencies_patch.read_bytes()).hexdigest(),
            "mc264_port_patch_sha256": sha256(
                (ROOT / "gradle/minecraft-26.4.patch").read_bytes()
            ).hexdigest(),
            "version": version,
            "artifacts": {
                target: verify_jar(
                    args.artifacts_dir / f"macluma-mc{target}-{version}.jar", version, target
                )
                for target in TARGET_DEPENDENCIES
            },
        }
        if args.verify_manifest and result != json.loads(args.verify_manifest.read_text()):
            raise ValueError("downloaded artifacts or checkout differ from the build manifest")
    except (BadZipFile, KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Release verification failed: {error}", file=sys.stderr)
        return 2
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
