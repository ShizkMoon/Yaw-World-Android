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


# Gson reflection models: class and field names ARE the JSON keys (no @SerializedName), so R8
# must keep them verbatim. The proguard rules keep whole packages for this; this gate checks
# the promise on the mapping R8 actually produced, so a model that moved out of a kept package
# (or a new one placed elsewhere) fails the check instead of dying on a release phone. Every
# class a `Gson().toJson/fromJson` call names by reflection lives in one of these.
GSON_MODEL_PACKAGES = (
    "gh.shizkmoon.yawworld.data.model.entity.",
    "gh.shizkmoon.yawworld.data.run.track.",
    "gh.shizkmoon.yawworld.data.run.session.",
    "gh.shizkmoon.yawworld.data.run.sensor.",
    "gh.shizkmoon.yawworld.data.geo.",
    "gh.shizkmoon.yawworld.data.session.",
    "gh.shizkmoon.yawworld.data.auth.",
    "gh.shizkmoon.yawworld.data.simulator.",
    "gh.shizkmoon.yawworld.data.account.",
)


def verify_mapping(mapping: Path) -> str | None:
    """The first kept-package class R8 renamed, or None when every one survived verbatim.

    mapping.txt lines are `original -> obfuscated:`; a line whose original and obfuscated
    names are identical means the class was kept whole. Nested classes read
    `Outer$Inner -> Outer$Inner`. R8's own synthetic classes (`$$ExternalSyntheticLambda…`,
    `R8$$…`) are not Gson models and are renamed even inside kept packages; the gate skips
    them rather than asking the impossible.
    """
    import re
    header = re.compile(r"^(\S+) -> (\S+):$")
    synthetic = re.compile(r"\$\$ExternalSyntheticLambda\d+$|^R8\$\$")
    with mapping.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            match = header.match(line)
            if not match:
                continue
            original, renamed = match.groups()
            if not any(original.startswith(p) for p in GSON_MODEL_PACKAGES):
                continue
            if synthetic.search(original):
                continue
            if original != renamed:
                return (f"{original} was renamed to {renamed}: a Gson reflection model outside "
                        f"the kept packages (app/proguard-rules.pro). Add its package there or "
                        f"move the class into one.")
    return None


def check_mapping(protocol: Path, simulator: Path) -> int:
    """The mapping gate, as a step of its own so `check.py mapping-gate` is runnable alone."""
    mapping = REPO / "app" / "build" / "outputs" / "mapping" / "release" / "mapping.txt"
    if not mapping.is_file():
        print("mapping.txt not found: run the release-apk step first (R8 writes it).")
        return 1
    problem = verify_mapping(mapping)
    if problem:
        print(problem)
        return 1
    print(f"ok    every Gson model package survives R8 verbatim ({mapping.name})")
    return 0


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
    parser.add_argument("--mapping-gate", action="store_true",
                        help="only verify the R8 mapping against the Gson model packages")
    args = parser.parse_args()
    if args.mapping_gate:
        return check_mapping(args.protocol_home, args.simulator_home)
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
            results.append((s["name"], "FAILED", seconds))
            continue
        # The release build's own promise: R8's mapping keeps every Gson reflection model
        # verbatim. Runs right after release-apk so a keep-rule gap is red in the same pass.
        if s["name"] == "release-apk":
            gate = check_mapping(args.protocol_home, args.simulator_home)
            if gate:
                failed.add("mapping-gate")
                results.append(("mapping-gate", "FAILED", time.perf_counter() - start))
                continue
            results.append(("mapping-gate", "ok", 0.0))
        results.append((s["name"], "ok", seconds))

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
