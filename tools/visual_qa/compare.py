"""Compare matched room captures. This is image evidence only."""
from pathlib import Path
import json
import math
import argparse

from room import active_renderer, digest, fullscreen_evidence, shot_keys


def read_capture(path, roi=(.72, .34, .91, .53)):
    from PIL import Image, ImageStat

    if not all(math.isfinite(coord) and 0 <= coord <= 1 for coord in roi):
        raise ValueError("Expected non-empty normalized --roi left top right bottom")
    data = json.loads((path / "capture.json").read_text())
    for key in ("world", "options", "classpath", "macluma.jar", "room-qa.jar"):
        if not data["inputs"].get(key):
            raise ValueError(f"Missing {key} digest in {path}")
    if not data.get("settings"):
        raise ValueError(f"Missing runtime settings in {path}")
    lines = (path / "console.log").read_text(errors="replace").splitlines()
    data["renderer"] = active_renderer(lines)
    # Archived probes predate SDL evidence. Only compare those to each other.
    display = data["inputs"].get("fullscreen")
    if display is not None or any("ROOM_FULLSCREEN " in line for line in lines):
        if display != fullscreen_evidence(lines):
            raise ValueError(f"Fullscreen evidence changed in {path}")
    sizes = set()
    values = {}
    for key in shot_keys(data["inputs"]):
        file = path / "game/screenshots" / (key + ".png")
        if digest(file) != data["shots"][key]:
            raise ValueError(f"Changed capture {file}")
        with Image.open(file) as image:
            sizes.add(image.size)
            w, h = image.size
            if display and (w, h) != (display["width"], display["height"]):
                raise ValueError(f"Capture dimensions differ from fullscreen framebuffer in {path}")
            # Default to the right iron wall of the generated room.
            x0, y0, x1, y1 = roi
            bounds = int(x0*w), int(y0*h), int(x1*w), int(y1*h)
            if not (0 <= bounds[0] < bounds[2] <= w and 0 <= bounds[1] < bounds[3] <= h):
                raise ValueError("Expected non-empty normalized --roi left top right bottom")
            crop = image.crop(bounds)
            values[key] = ImageStat.Stat(crop.convert("RGB")).median
    if len(sizes) != 1:
        raise ValueError("Output size changed within a capture")
    if len(set(tuple(rgb) for rgb in values.values())) == 1:
        raise ValueError(f"Wall does not respond to any control in {path}. Inspect the images.")
    return data, sizes.pop(), values


def check_torch(values, minimum):
    """Optional per-scene regression gate for a wall lit by a warm torch."""
    if not 1 <= minimum <= 255:
        raise ValueError("Expected --min-red in 1..255")
    for shot, rgb in values.items():
        if shot in ("unlit", "open-unlit"):
            continue
        control = "open-unlit" if shot in ("opening", "open") else "unlit"
        contribution = rgb[0] - values[control][0]
        if contribution < minimum:
            raise ValueError(f"Candidate {shot} red delta {contribution} below {minimum} against {control}")


def compare(before, after, minimum=None):
    a, size, left = before
    b, other_size, right = after
    different = [key for key in a["inputs"].keys() | b["inputs"].keys()
                 if key != "macluma.jar" and a["inputs"].get(key) != b["inputs"].get(key)]
    if a["renderer"] != b["renderer"]:
        raise ValueError(f"Renderer mismatch: {a['renderer']} vs {b['renderer']}")
    if different or size != other_size or a["settings"] != b["settings"]:
        raise ValueError(f"Unmatched captures. Check camera, settings, dimensions and {sorted(different)}")
    for data, values in ((a, left), (b, right)):
        print(data["inputs"]["macluma.jar"], size, data["renderer"], data["settings"])
        for name, rgb in values.items():
            print(f"  {name:12} {rgb}")
        for lit, unlit in (("closed", "unlit"), ("open", "open-unlit")):
            delta = [x-y for x, y in zip(values[lit], values[unlit])]
            print(f"  {lit} torch contribution (display RGB difference): {delta}")
    if minimum is not None:
        check_torch(right, minimum)
        print(f"Candidate torch red delta reached {minimum} or more in every lit shot.")
    print("Inspect the wall and controls in both runs. These pixels do not measure linear energy or FPS.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--roi", nargs=4, type=float, default=(.72, .34, .91, .53))
    parser.add_argument("--min-red", type=int)
    args = parser.parse_args()
    try:
        print("Measurement region", *args.roi)
        compare(read_capture(args.before, args.roi), read_capture(args.after, args.roi), args.min_red)
    except ImportError:
        parser.error("Image comparison requires Pillow in the active Python environment")
    except (KeyError, ValueError, OverflowError, OSError) as error:
        parser.error(str(error))
