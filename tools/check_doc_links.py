#!/usr/bin/env python3
"""Check inline local links against tracked paths, including staged changes."""

import posixpath
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
LINK = re.compile(r"\]\(([^)\n]+)\)")


def main() -> int:
    listing = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
    files = set(listing.decode().rstrip("\0").split("\0"))
    directories = {str(parent) for name in files for parent in Path(name).parents}
    errors = 0
    checked = 0
    for name in sorted(files):
        if not name.endswith(".md"):
            continue
        page = ROOT / name
        if not page.is_file():
            print(f"{name}: missing tracked document", file=sys.stderr)
            errors += 1
            continue
        for number, line in enumerate(page.read_text(encoding="utf-8").splitlines(), 1):
            for target in LINK.findall(line):
                url = urlsplit(target)
                if url.scheme in {"https", "http", "mailto"} or not url.path:
                    continue
                checked += 1
                dest = posixpath.normpath(posixpath.join(posixpath.dirname(name), unquote(url.path)))
                if url.scheme or (dest not in files and dest not in directories) or not (ROOT / dest).exists():
                    print(f"{name}:{number}: untracked or missing link target {target}", file=sys.stderr)
                    errors += 1
    print(f"Checked {checked} local document links, {errors} errors")
    return int(errors > 0)


if __name__ == "__main__":
    sys.exit(main())
