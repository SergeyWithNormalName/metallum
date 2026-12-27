"""Render the shared GitHub and Modrinth text for releases without a gallery."""
from pathlib import Path
import re
import sys


SOURCE = Path(__file__).resolve().parents[1] / "docs/RELEASE.md"
OPEN = "<!-- gallery:start -->"
CLOSE = "<!-- gallery:end -->"


def automatic_notes(markdown: str) -> str:
    lines = []
    gallery = False
    for line in markdown.splitlines():
        marker = line.strip()
        if marker in (OPEN, CLOSE):
            if (marker == OPEN and gallery) or (marker == CLOSE and not gallery):
                raise ValueError(f"Unbalanced gallery marker {marker}")
            gallery = marker == OPEN
        elif not gallery:
            lines.append(line)
    if gallery:
        raise ValueError("Unclosed release gallery")
    text = re.sub(r"\n{3,}", "\n\n", "\n".join(lines)).strip()
    if not text or re.search(r"!\[|<img\b|/releases/download/\S+\.(?:png|jpe?g|webp|gif)\b", text, re.I):
        raise ValueError("Expected nonempty release notes with no unattached gallery images")
    return text + "\n"


if __name__ == "__main__":
    sys.stdout.write(automatic_notes(SOURCE.read_text(encoding="utf-8")))
