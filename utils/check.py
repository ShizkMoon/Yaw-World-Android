#!/usr/bin/env python3
"""Runs what release.yml runs, plus the tests of the two Rust repositories, from one command.

The steps run in this order: protocol-tests, simulator-tests, protocol-host-lib,
simulator-host-lib, unit-tests, release-apk.

    python -I -X utf8 utils/check.py                 # every step
    python -I -X utf8 utils/check.py unit-tests      # only the named steps

A failed step doesn't stop the run, so one pass shows everything that needs
fixing; a step that needs a failed one is skipped instead. The exit code is
non-zero when any step failed or was skipped.

The Rust repositories are looked up next to this one; --protocol-home and
--simulator-home name other checkouts, the same ones the Gradle properties
yawWorld.protocolHome / yawWorld.simulatorHome take.
"""
import argparse
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent


def step(name, cwd, *command, env=None, needs=()):
    return {"name": name, "cwd": cwd, "command": command, "env": env or {}, "needs": needs}


def steps(protocol: Path, simulator: Path) -> list[dict]:
    gradlew = "gradlew.bat" if os.name == "nt" else "./gradlew"
    homes = {"YAW_WORLD_PROTOCOL_HOME": str(protocol), "YAW_WORLD_SIMULATOR_HOME": str(simulator)}
    return [
        step("protocol-tests", protocol, "cargo", "test"),
        step("simulator-tests", simulator, "cargo", "test"),
        # cargo test rebuilds the host DLL without jni-bridge, which leaves the JVM tests without
        # a single Java_ symbol; these are release.yml's step that puts the testable one back.
        step("protocol-host-lib", protocol, "cargo", "build", "--features", "jni-bridge"),
        step("simulator-host-lib", simulator, "cargo", "build", "--features", "jni-bridge"),
        # --rerun: the test task doesn't track the host DLLs it loads at runtime, so after a
        # Rust-only change Gradle would call it up-to-date and no test would run at all.
        step("unit-tests", REPO, gradlew, ":app:testDebugUnitTest", "--rerun", "--console=plain", env=homes,
             needs=("protocol-host-lib", "simulator-host-lib")),
        step("release-apk", REPO, gradlew, ":app:assembleRelease", "--console=plain",
             f"-PyawWorld.protocolHome={protocol}", f"-PyawWorld.simulatorHome={simulator}"),
    ]


def problems_in(protocol: Path, simulator: Path) -> list[str]:
    """What stops every step up front; empty when the environment can run them."""
    found = []
    if not shutil.which("cargo"):
        found.append("cargo is not on PATH: the Rust toolchain is needed (AGENTS.md §3.3).")
    if not shutil.which("cargo-ndk"):
        found.append("cargo-ndk is not on PATH: release-apk builds the .so files with it (AGENTS.md §3.3).")
    java_home = os.environ.get("JAVA_HOME")
    java = Path(java_home, "bin", "java.exe" if os.name == "nt" else "java") if java_home else None
    if not (java and java.is_file()) and not shutil.which("java"):
        found.append("JAVA_HOME doesn't point at a JDK and java is not on PATH: gradlew needs one of them.")
    for name, home in (("protocol", protocol), ("simulator", simulator)):
        if not (home / "Cargo.toml").is_file():
            found.append(f"{name} checkout not found at {home}: clone it next to this repository "
                         f"or pass --{name}-home (a Windows-style path on Windows).")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("steps", nargs="*", metavar="STEP", help="only the named steps; default: all of them")
    parser.add_argument("--protocol-home", type=Path, default=REPO.parent / "yaw-world-protocol")
    parser.add_argument("--simulator-home", type=Path, default=REPO.parent / "yaw-world-running-simulator")
    args = parser.parse_args()
    everything = steps(args.protocol_home, args.simulator_home)
    names = [s["name"] for s in everything]
    unknown = [name for name in args.steps if name not in names]
    if unknown:
        parser.error(f"unknown step(s) {', '.join(unknown)}; choose from: {', '.join(names)}")
    problems = problems_in(args.protocol_home, args.simulator_home)
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 2

    results = []  # (step name, status, seconds)
    failed = set()
    for s in (s for s in everything if not args.steps or s["name"] in args.steps):
        print(f"\n==> {s['name']}")
        blocked = [name for name in s["needs"] if name in failed]
        if blocked:
            results.append((s["name"], "SKIPPED", 0.0))
            print(f"skipped: {' and '.join(blocked)} failed")
            continue
        start = time.perf_counter()
        try:
            code = subprocess.run(s["command"], cwd=s["cwd"], env={**os.environ, **s["env"]}).returncode
        except OSError as error:
            print(error)
            code = 1
        seconds = time.perf_counter() - start
        if code:
            failed.add(s["name"])
        results.append((s["name"], "ok" if not code else "FAILED", seconds))

    print()
    for name, status, seconds in results:
        print(f"  {name:<22} {status:<8} {seconds:6.1f}s")
    if failed:
        print(f"\n{len(failed)} step(s) failed.")
        return 1
    print("\nAll checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
