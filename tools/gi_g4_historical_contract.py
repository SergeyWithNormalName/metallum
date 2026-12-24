#!/usr/bin/env python3
"""Verify retained G4 receipts against their exact historical source tree.

Current source uses a later six-face transport and must be validated separately;
this check deliberately does not transfer historical acceptance to that source.
"""
from __future__ import annotations

import hashlib
import json
import subprocess
import sys
import tempfile
from pathlib import Path

COMMIT = 'c7a9a8adc6fb133641b2821c0cea12687dc6d792'
EVIDENCE = Path('benchmark/gi/g4-transport-evidence-v1.json')


def run(command: list[str], *, cwd: Path) -> None:
    result = subprocess.run(command, cwd=cwd, text=True, capture_output=True, check=False)
    if result.returncode:
        raise RuntimeError((result.stderr or result.stdout).strip() or f'command failed: {command[0]}')
    if result.stdout:
        print(result.stdout.strip())


def artifacts(value: object):
    if isinstance(value, dict):
        if isinstance(value.get('path'), str) and isinstance(value.get('sha256'), str):
            yield value['path'], value['sha256']
        for child in value.values():
            yield from artifacts(child)
    elif isinstance(value, list):
        for child in value:
            yield from artifacts(child)


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    run(['git', '-c', 'core.fsmonitor=false', 'merge-base', '--is-ancestor', COMMIT, 'HEAD'], cwd=root)
    current = (root / EVIDENCE).read_bytes()
    evidence = json.loads(current)
    entries = list(artifacts(evidence))
    if not entries:
        raise RuntimeError('G4 evidence does not reference its historical artifacts')
    for name, expected in entries:
        path = Path(name)
        if path.is_absolute() or '..' in path.parts or digest(root / path) != expected:
            raise RuntimeError(f'current historical artifact is missing or differs: {name}')
    with tempfile.TemporaryDirectory(prefix='metallum-g4-historical-') as temp:
        snapshot = Path(temp) / 'source'
        run(['git', 'clone', '--shared', '--no-checkout', '--quiet', str(root), str(snapshot)], cwd=root)
        run(['git', 'checkout', '--detach', '--quiet', COMMIT], cwd=snapshot)
        if (snapshot / EVIDENCE).read_bytes() != current:
            raise RuntimeError('current G4 evidence differs from its attested historical source')
        run([sys.executable, 'tools/gi_g4_contract.py', '--root', '.'], cwd=snapshot)
    print('G4 historical evidence verified at its source commit; current six-face runtime remains a separate contract')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, json.JSONDecodeError) as failure:
        print(f'G4 historical evidence FAILED: {failure}', file=sys.stderr)
        raise SystemExit(1)
