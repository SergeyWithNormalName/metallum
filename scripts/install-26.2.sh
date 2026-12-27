#!/usr/bin/env bash
set -euo pipefail
exec python3 -B "$(dirname "${BASH_SOURCE[0]}")/../tools/install_macluma.py" 26.2 "$@"
