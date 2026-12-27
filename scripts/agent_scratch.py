#!/usr/bin/env python3
"""Run a local probe with a disposable scratch directory and a disk-space reserve."""
import argparse
import contextlib
import fcntl
import os
from pathlib import Path
import shutil
import signal
import stat
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
GIB = 2**30
MINIMUM_FREE_GIB = 25


def check_space(path, expected_growth):
    free = shutil.disk_usage(path).free
    needed = MINIMUM_FREE_GIB + expected_growth
    print(f"{free / GIB:.1f} GiB free, {needed} GiB required before starting", flush=True)
    return free >= needed * GIB


def remove_disposable_tree(path, original):
    """Remove the same directory we created, without traversing links or mounts."""
    current = path.lstat()
    if (not stat.S_ISDIR(current.st_mode) or current.st_uid != os.getuid()
            or (current.st_dev, current.st_ino) != (original.st_dev, original.st_ino)):
        raise ValueError(f"Scratch directory was replaced: {path}")
    if not shutil.rmtree.avoids_symlink_attacks:
        raise ValueError("This Python lacks symlink-safe recursive deletion")

    def raise_walk_error(error):
        raise error

    for parent, directories, _ in os.walk(path, onerror=raise_walk_error, followlinks=False):
        for name in directories:
            child = Path(parent) / name
            if child.lstat().st_dev != current.st_dev or child.is_mount():
                raise ValueError(f"Found a mount in scratch: {child}")
    shutil.rmtree(path)


def group_is_running(pid):
    try:
        os.killpg(pid, 0)
    except ProcessLookupError:
        return False
    return True


@contextlib.contextmanager
def compiler_temp_path(job):
    # Swift 6.4's macOS driver can trap even on --version when TMPDIR contains
    # non-ASCII characters. Keep all payloads on the checked volume.
    if sys.platform != "darwin" or str(job).isascii():
        yield job
        return
    with tempfile.TemporaryDirectory(prefix="macluma-", dir="/tmp") as alias:
        link = Path(alias) / "tmp"
        link.symlink_to(job.resolve(), target_is_directory=True)
        yield link


def run(scratch_root, expected_growth, command):
    scratch_root.mkdir(mode=0o700, exist_ok=True)
    fd = os.open(scratch_root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        root_info = os.fstat(fd)
        if root_info.st_uid != os.getuid() or root_info.st_mode & 0o022:
            raise ValueError(f"Scratch root must be owner-controlled: {scratch_root}")
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("Another managed probe is using this checkout's scratch directory", file=sys.stderr)
            return 75
        if not check_space(scratch_root, expected_growth):
            return 75
        job = Path(tempfile.mkdtemp(prefix="probe-", dir=scratch_root))
        original = job.lstat()
        print(f"Disposable output directory: {job}", flush=True)
        cache = job / "modules"
        cache.mkdir()
        with compiler_temp_path(job) as tmp:
            env = dict(os.environ, AGENT_SCRATCH=str(job), TMPDIR=str(tmp),
                       CLANG_MODULE_CACHE_PATH=str(cache))
            try:
                child = subprocess.Popen(command, env=env, start_new_session=True)
            except OSError:
                print(f"Could not start the probe, retaining {job}", file=sys.stderr)
                raise
            try:
                code = child.wait()
            except KeyboardInterrupt:
                try:
                    os.killpg(child.pid, signal.SIGINT)
                    child.wait(timeout=5)
                except (ProcessLookupError, subprocess.TimeoutExpired):
                    pass
                print(f"Interrupted, retaining {job}", file=sys.stderr)
                return 130
        if code or group_is_running(child.pid):
            print(f"Retaining {job} for inspection", file=sys.stderr)
            return (128 - code if code < 0 else code) or 75
        try:
            remove_disposable_tree(job, original)
        except (OSError, ValueError):
            print(f"Cleanup stopped in {job}", file=sys.stderr)
            raise
        print(f"Removed disposable output: {job}")
        return 0
    finally:
        os.close(fd)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "run"))
    parser.add_argument("--reserve-gib", type=int, default=0, help="expected temporary growth in GiB")
    argv = sys.argv[1:]
    separator = argv.index("--") if "--" in argv else len(argv)
    args = parser.parse_args(argv[:separator])
    command = argv[separator + 1:]
    if args.reserve_gib < 0:
        parser.error("--reserve-gib must be nonnegative")
    if args.action == "check":
        if command:
            parser.error("check takes no command")
        return 0 if check_space(ROOT, args.reserve_gib) else 75
    if not command:
        parser.error("Run a disposable probe with run [--reserve-gib N] -- command ...")
    if os.environ.get("AGENT_SCRATCH"):
        parser.error("Use the parent probe's AGENT_SCRATCH for nested commands")
    try:
        return run(ROOT / ".agent-scratch", args.reserve_gib, command)
    except (OSError, ValueError) as error:
        print(error, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
