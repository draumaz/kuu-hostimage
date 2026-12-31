#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Generate, check, apply or reverse the self-contained frameworks/base diff."""
import argparse
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
USB = "services/usb/java/com/android/server/usb"


def patch(profile):
    src = ROOT / "framework"
    board = ROOT / "devices" / profile / "KuuImageProfile.java"
    parts = [(src / "android-17.patch").read_bytes()]
    for source in [*sorted(src.glob("Kuu*.java")), board]:
        path = f"{USB}/{source.name}"
        lines = source.read_bytes().splitlines(keepends=True)
        if not lines or not lines[-1].endswith(b"\n"):
            raise ValueError(f"Expected newline-terminated source in {source}")
        parts.append((f"diff --git a/{path} b/{path}\nnew file mode 100644\n"
                      f"--- /dev/null\n+++ b/{path}\n@@ -0,0 +1,{len(lines)} @@\n").encode())
        parts.extend(b"+" + line for line in lines)
    return b"".join(parts)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("action", choices=["diff", "check", "apply", "revert"])
    cli.add_argument("--profile", default="duo", choices=sorted(
        p.parent.name for p in (ROOT / "devices").glob("*/KuuImageProfile.java")))
    cli.add_argument("--base", type=Path, help="Path to frameworks/base")
    args = cli.parse_args()
    data = patch(args.profile)
    if args.action == "diff":
        sys.stdout.buffer.write(data)
        return
    if not args.base or not (args.base / USB / "UsbService.java").is_file():
        cli.error("Pass --base pointing to the root of frameworks/base")
    base = args.base.resolve()
    if Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"],
                                    cwd=base, text=True).strip()) != base:
        cli.error("Expected frameworks/base to be a Git project root")
    command = ["git", "apply", "--whitespace=error"]
    if args.action == "revert":
        command.append("--reverse")
        # Reverse application deletes added files. Never discard local edits.
        for src in [*(ROOT / "framework").glob("Kuu*.java"),
                    ROOT / "devices" / args.profile / "KuuImageProfile.java"]:
            target = base / USB / src.name
            if target.is_symlink() or not target.is_file() or target.read_bytes() != src.read_bytes():
                cli.error(f"Missing or modified file: {target}")
    subprocess.run(command + ["--check", "-"], cwd=base, input=data, check=True)
    if args.action != "check":
        subprocess.run(command + ["-"], cwd=base, input=data, check=True)


if __name__ == "__main__":
    main()
