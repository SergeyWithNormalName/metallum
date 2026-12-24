#!/usr/bin/env python3
"""Create a small deterministic LabPBR 1.3 fixture pack, without altering game assets."""
import argparse
import json
import struct
import zlib
from pathlib import Path


def png(path, width, height, pixel):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    raw = b"".join(b"\0" + b"".join(bytes(pixel(x, y)) for x in range(width)) for y in range(height))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
                    + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "pack.mcmeta").write_text(json.dumps({"pack": {
        "description": "Metallum LabPBR 1.3 validation: normals, metals, AO, porosity and emission",
        "min_format": [88, 0], "max_format": [88, 0]}}, indent=2))
    assets = args.output / "assets/minecraft"
    declaration = assets / "optifine/texture.properties"
    declaration.parent.mkdir(parents=True, exist_ok=True)
    declaration.write_text("format=lab-pbr/1.3\n")
    blocks = assets / "textures/block"
    # Four materials, including a normal-only fallback and a static map for animated water.
    png(blocks / "iron_block_n.png", 16, 16, lambda x, y: (160 if x < 8 else 96, 128, 255, 255))
    png(blocks / "iron_block_s.png", 16, 16, lambda x, y: (240 if x < 8 else 96, 230, 0, 255))
    png(blocks / "stone_n.png", 8, 8, lambda x, y: (128, 160 if y < 4 else 96, 255 if x < 4 else 128, 255))
    png(blocks / "stone_s.png", 8, 8, lambda x, y: (64, 10, 64 if x < 4 else 0, 128 if x < 4 and y < 4 else 0))
    png(blocks / "dirt_n.png", 16, 16, lambda x, y: (160, 128, 200, 255))
    png(blocks / "water_still_s.png", 16, 16, lambda x, y: (230, 5, 0, 255))
    print(args.output.resolve())


if __name__ == "__main__":
    main()
