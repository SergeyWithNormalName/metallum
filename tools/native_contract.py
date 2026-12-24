#!/usr/bin/env python3
"""Check Swift export ownership and Java references, or locate a bridge symbol."""
import argparse
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
NATIVE = Path("src/main/native")
CLIENT = Path("src/main/java/com/metallum/client")
BRIDGE = CLIENT / "metal/render/bridge/MetalNativeBridge.java"
COUNTERS = CLIENT / "benchmark/FrameInterpolationCounters.java"
TELEMETRY = NATIVE / "interpolation/FiTelemetry.swift"
EXPORT = re.compile(r'^\s*@_cdecl\("([^"]+)"\)', re.M)
DOWNCALL = re.compile(r'\b(?:downcall(?:WithoutCritical)?|optionalDowncallWithoutCritical)\(\s*(?:LAB_LOOKUP|lookup),\s*"([^"]+)"')
OWNER = "MetallumFrameInterpolationCoordinator"


def declarations(text, pattern, path):
    for match in pattern.finditer(text):
        yield match[1], f"{path}:{text.count(chr(10), 0, match.start(1)) + 1}"


def verify_counters(java, swift):
    selectors = dict(re.findall(r'\bFI_TRANSPORT_(\w+)\s*=\s*(\d+);', java))
    count = int(selectors.pop("COUNTER_COUNT"))
    body = swift.split("func metallum_frame_interpolation_telemetry_counter_v1(", 1)[1].split("default:", 1)[0]
    cases = re.findall(r'^\s*case (\d+):', body, re.M)
    expected = list(range(count))
    if not count or sorted(map(int, cases)) != expected or sorted(map(int, selectors.values())) != expected:
        raise ValueError("FI telemetry must have one Swift case and one Java selector per index")
    return count


def scan(root):
    exports = {}
    for file in sorted((root / NATIVE).rglob("*.swift")):
        path = file.relative_to(root)
        text = file.read_text()
        if (path != NATIVE / (OWNER + ".swift") and path.parent != NATIVE / "interpolation"
                and re.search(r'\b' + OWNER + r'\b', text)):
            raise ValueError(f"{path} accesses the interpolation owner outside its subsystem")
        for name, location in declarations(text, EXPORT, path):
            if name in exports:
                raise ValueError(f"Duplicate {name} at {exports[name]} and {location}")
            exports[name] = location
    downcalls = dict(declarations((root / BRIDGE).read_text(), DOWNCALL, BRIDGE))
    if not downcalls:
        raise ValueError("No literal Java downcalls found. Check the parser and bridge registration.")
    for symbol, location in downcalls.items():
        if symbol not in exports:
            raise ValueError(f"{location} requires missing Swift export {symbol}")
    count = verify_counters((root / COUNTERS).read_text(), (root / TELEMETRY).read_text())
    return exports, downcalls, count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("match", nargs="?", help="Case-insensitive part of a Swift export name")
    args = parser.parse_args()
    try:
        exports, downcalls, count = scan(ROOT)
    except (OSError, ValueError, KeyError, IndexError) as error:
        sys.exit(f"Native contract failure: {error}")
    print(f"{len(exports)} Swift exports, {len(downcalls)} literal Java downcalls, {count} FI selectors")
    if args.match:
        hits = [name for name in sorted(exports) if args.match.lower() in name.lower()]
        if not hits:
            parser.error(f"No export containing {args.match}")
        for name in hits:
            print(name, exports[name], downcalls.get(name, "(no literal bridge binding)"), sep="  ")


if __name__ == "__main__":
    main()
