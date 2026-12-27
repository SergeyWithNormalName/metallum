"""Check the actual ElyPrismLauncher release mod without changing any profile."""
import argparse
import json
from pathlib import Path
import sys
import zipfile

if __package__:
    from .room import LIVE, digest
else:
    from room import LIVE, digest


def metadata(path):
    with zipfile.ZipFile(path) as jar:
        if "fabric.mod.json" not in jar.namelist():
            return {}
        description = json.loads(jar.read("fabric.mod.json"))
        if not isinstance(description, dict):
            raise ValueError(f"Invalid Fabric metadata in {path}")
        return description


def installed_jars(mods):
    if not mods.is_dir():
        raise ValueError(f"Missing profile mods directory {mods}")
    return [p for p in sorted(mods.glob("*.jar")) if not p.name.startswith(".")
            and p.is_file() and metadata(p).get("id") == "metallum"]


def verify(candidate, mods):
    description = metadata(candidate)
    dependencies = description.get("depends")
    if (description.get("id") != "metallum" or not isinstance(dependencies, dict)
            or dependencies.get("minecraft") != "=26.4"):
        raise ValueError("Expected a MacLuma 26.4 release JAR")
    # The display version and filename can stay the same across local rebuilds.
    installed = installed_jars(mods)
    if len(installed) != 1:
        raise ValueError(f"Expected exactly one MacLuma JAR in {mods}, found {[p.name for p in installed]}")
    candidate_hash = digest(candidate)
    live_hash = digest(installed[0])
    print("Candidate", candidate_hash, candidate)
    print("Installed", live_hash, installed[0])
    if candidate_hash != live_hash:
        raise ValueError("26.4 Metal has a DIFFERENT build. Check which JAR was tested before installing.")
    print("Match on disk. A running client may still have an earlier build loaded.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    try:
        verify(parser.parse_args().jar, LIVE / "mods")
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        sys.exit(f"Profile check failed: {error}")
