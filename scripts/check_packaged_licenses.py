#!/usr/bin/env python3
"""Verify the offline notices in assembled release APKs or AABs against their sources."""

from __future__ import annotations

import argparse
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
FLAVORS = ("github", "play")
NOTICES = {
    "assets/licenses/trivia/LGPL-3.0.txt": ROOT / "LICENSE",
    "assets/licenses/trivia/GPL-3.0.txt": ROOT / "COPYING.GPL3",
    "assets/licenses/nord/Nord-MIT.txt": ROOT / "app/src/main/assets/licenses/nord/Nord-MIT.txt",
}


def verify_archive(archive_path: Path) -> None:
    if not archive_path.is_file():
        raise SystemExit(f"Release archive not found: {archive_path}")
    prefix = "base/" if archive_path.suffix.lower() == ".aab" else ""
    with ZipFile(archive_path) as archive:
        names = set(archive.namelist())
        for entry, origin in NOTICES.items():
            packaged = f"{prefix}{entry}"
            if packaged not in names or archive.read(packaged) != origin.read_bytes():
                raise SystemExit(f"{archive_path.name}: {packaged} differs from {origin.relative_to(ROOT)}")
    print(f"{archive_path.name}: verified {len(NOTICES)} bundled licence texts.")


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "flavors",
        nargs="*",
        metavar="{github,play}",
        help="Distribution flavor(s) to check under app/build/outputs/apk/<flavor>/release (default: all).",
    )
    parser.add_argument(
        "--archive",
        action="append",
        default=[],
        type=Path,
        dest="archives",
        help="Explicit release APK or AAB path to verify.",
    )
    args = parser.parse_args(argv)
    unknown = [flavor for flavor in args.flavors if flavor not in FLAVORS]
    if unknown:
        parser.error(f"invalid flavor(s): {', '.join(unknown)} (choose from {', '.join(FLAVORS)})")
    if args.archives and args.flavors:
        parser.error("Cannot combine --archive with positional flavor names.")
    return args


def main(argv: list[str] | None = None, *, root: Path = ROOT) -> int:
    args = parse_args(argv)
    if args.archives:
        for archive_path in args.archives:
            verify_archive(archive_path)
        return 0
    for flavor in args.flavors or FLAVORS:
        folder = root / "app/build/outputs/apk" / flavor / "release"
        apks = sorted(folder.glob("*.apk"))
        if not apks:
            raise SystemExit(f"No {flavor} release APK in {folder}")
        for apk in apks:
            verify_archive(apk)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
