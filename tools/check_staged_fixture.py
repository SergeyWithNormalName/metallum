"""Check the static 26.2 fixture and tracked settings on private file copies."""
import json
from pathlib import Path
import shutil
import sys
import tempfile

import metal_benchmark_fixture as fixture


def check(root):
    run = root / "run"
    config = run / "config"
    route = root / "benchmark/routes/hdrtest-static-v1.json"
    spec = root / "benchmark/settings/native-hdr-fancy-v1.json"
    fixture.route_values(route)
    expected = json.loads(route.read_text())["fixture"]
    world = run / "benchmark-fixtures/hdrtest-static-v1/world"
    fixture.verify_fixture(world, expected["sha256"])
    print("Verified immutable world", expected["sha256"])
    with tempfile.TemporaryDirectory(prefix="macluma-settings-") as temp:
        files = [run / "options.txt", *(config / f"metallum-{name}.properties"
                 for name in ("hdr", "metalfx", "renderer", "metalfx-temporal"))]
        options, hdr, fx, renderer, temporal = (Path(shutil.copyfile(p, Path(temp) / p.name)) for p in files)
        fixture.apply_runtime_settings(spec, options, hdr, fx, renderer, temporal)
        fixture.settings_values(spec, options, hdr, fx, config / "sodium-options.json",
                                config / "sodium-mixins.properties", run / "resourcepacks",
                                run / "data/fabric_default_resource_packs.json", renderer, temporal)
    print("Verified native-hdr-fancy-v1 on temporary copies. Run preflight separately for current settings.")


if __name__ == "__main__":
    try:
        check(Path(__file__).resolve().parents[1])
    except (fixture.FixtureError, OSError, ValueError) as error:
        sys.exit(f"Fixture check failed: {error}")
