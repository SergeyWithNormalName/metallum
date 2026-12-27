"""Install one verified local build in the existing ElyPrismLauncher profile."""
import argparse
from datetime import datetime
import fcntl
import os
from pathlib import Path
import shutil
import sys
import tempfile
import zipfile

from macluma_release_artifacts import verify_runtime
from visual_qa.profile_jar import installed_jars, metadata
from visual_qa.room import digest


def validate(candidate, target):
    mod = metadata(candidate)
    version = mod.get("version")
    depends = mod.get("depends")
    if (mod.get("id") != "metallum" or not isinstance(depends, dict)
            or depends.get("minecraft") != "=" + target or not isinstance(version, str)
            or not version or candidate.name != f"macluma-mc{target}-{version}.jar"):
        raise ValueError(f"Expected a Minecraft {target} MacLuma JAR matching its Fabric metadata")
    with zipfile.ZipFile(candidate) as jar:
        if len(set(jar.namelist())) != len(jar.namelist()) or jar.testzip() is not None:
            raise ValueError(f"Corrupt or ambiguous JAR: {candidate}")
        verify_runtime(jar)


def install(candidate, target, profile):
    expected = digest(candidate)
    validate(candidate, target)
    mods = profile / "mods"
    if not mods.is_dir():
        print(f"Profile «{target} Metal» not installed at {profile}. Build only.")
        print(expected, candidate)
        return
    # Serialize updates without putting a lock file in the profile.
    fd = os.open(mods, os.O_RDONLY | os.O_DIRECTORY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        replace_mod(candidate, expected, mods)
    finally:
        os.close(fd)


def replace_mod(candidate, expected, mods):
    destination = mods / candidate.name
    old = installed_jars(mods)
    if destination.is_symlink() or any(path.is_symlink() for path in old):
        raise ValueError("A MacLuma JAR is a symbolic link. No files changed.")
    if destination.exists() and destination not in old:
        raise ValueError(f"Refusing to replace an unrelated file at {destination}")
    if old == [destination] and digest(destination) == expected:
        print("Already installed", expected, destination)
        return

    root = mods.parent / ".metallum-backups"
    root.mkdir(exist_ok=True)
    backup = Path(tempfile.mkdtemp(prefix=datetime.now().strftime("build-%Y%m%dT%H%M%S-"), dir=root))
    print("MacLuma backup", backup, flush=True)
    with tempfile.TemporaryDirectory(prefix=".macluma-", dir=mods) as staging:
        pending = Path(staging) / "pending"
        shutil.copy2(candidate, pending)
        if digest(pending) != expected:
            raise OSError("Staged MacLuma JAR does not match the build")
        previous = backup / destination.name
        if destination in old:
            shutil.copy2(destination, previous)
            if digest(previous) != digest(destination):
                raise OSError("MacLuma backup verification failed")
        pending.replace(destination)
        try:
            for path in old:
                if path != destination:
                    path.replace(backup / path.name)
            if installed_jars(mods) != [destination] or digest(destination) != expected:
                raise OSError("Installed MacLuma JAR verification failed")
        except BaseException:
            # A failed rename or verification must not leave a mixed installation.
            if destination not in old:
                destination.unlink(missing_ok=True)
            for saved in backup.glob("*.jar"):
                saved.replace(mods / saved.name)
            raise
    print("Installed", expected, destination)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=("26.2", "26.4"))
    parser.add_argument("jar", type=Path)
    args = parser.parse_args()
    instance = Path.home() / "Library/Application Support/ElyPrismLauncher/instances" / (args.target + " Metal")
    try:
        install(args.jar, args.target, instance / (".minecraft" if args.target == "26.2" else "minecraft"))
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        sys.exit(f"MacLuma installation failed: {error}")
