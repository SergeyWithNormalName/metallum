#!/usr/bin/env python3
"""Acquire a per-user, machine-wide lock before starting a Metal benchmark."""

from __future__ import annotations

import fcntl
import os
import signal
import subprocess
import sys


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: metal_benchmark_lock.py COMMAND [ARG ...]", file=sys.stderr)
        return 2

    lock_path = f"/tmp/metallum-metal-benchmark-{os.getuid()}.lock"
    try:
        lock_fd = os.open(lock_path, os.O_CREAT | os.O_RDWR, 0o600)
    except OSError as error:
        print(f"ERROR: cannot open benchmark lock {lock_path}: {error}", file=sys.stderr)
        return 2

    try:
        try:
            fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print(
                "ERROR: another Metallum benchmark launcher is active on this machine. "
                "Wait for it to finish, then retry.",
                file=sys.stderr,
            )
            return 75
        except OSError as error:
            print(f"ERROR: cannot acquire benchmark lock {lock_path}: {error}", file=sys.stderr)
            return 2

        # Own the lock in the launcher. Detached helpers such as Git's filesystem
        # monitor can outlive the benchmark and must never inherit its descriptor.
        environment = os.environ.copy()
        environment["METALLUM_BENCHMARK_LOCK_HELD"] = "1"
        command = sys.argv[1:]
        try:
            child = subprocess.Popen(command, env=environment, close_fds=True)
        except OSError as error:
            print(f"ERROR: cannot start benchmark launcher {command[0]}: {error}", file=sys.stderr)
            return 2

        def forward_shutdown(received_signal: int, _frame: object) -> None:
            child.send_signal(received_signal)

        signal.signal(signal.SIGTERM, forward_shutdown)
        signal.signal(signal.SIGINT, forward_shutdown)
        result = child.wait()
        return 128 - result if result < 0 else result
    finally:
        os.close(lock_fd)


if __name__ == "__main__":
    raise SystemExit(main())
