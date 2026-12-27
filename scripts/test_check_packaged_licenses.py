#!/usr/bin/env python3
"""Tests for scripts/check_packaged_licenses.py."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

import check_packaged_licenses


def _write_archive(path: Path, entries: dict[str, bytes]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(path, "w") as archive:
        for name, data in entries.items():
            archive.writestr(name, data)


def _canonical_notices(prefix: str = "") -> dict[str, bytes]:
    return {
        f"{prefix}{entry}": origin.read_bytes()
        for entry, origin in check_packaged_licenses.NOTICES.items()
    }


class CheckPackagedLicensesTest(unittest.TestCase):
    def test_verify_apk_accepts_all_canonical_notices(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "app-github-release-unsigned.apk"
            _write_archive(apk, _canonical_notices())
            check_packaged_licenses.verify_archive(apk)

    def test_verify_aab_accepts_base_module_canonical_notices(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            aab = Path(tmp) / "app-play-release.aab"
            _write_archive(aab, _canonical_notices(prefix="base/"))
            check_packaged_licenses.verify_archive(aab)

    def test_verify_aab_rejects_missing_notice(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            aab = Path(tmp) / "app-play-release.aab"
            entries = _canonical_notices(prefix="base/")
            entries.pop("base/assets/licenses/trivia/LGPL-3.0.txt")
            _write_archive(aab, entries)
            with self.assertRaises(SystemExit):
                check_packaged_licenses.verify_archive(aab)

    def test_verify_apk_rejects_modified_notice(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "app-github-release.apk"
            entries = _canonical_notices()
            entries["assets/licenses/nord/Nord-MIT.txt"] = b"corrupted"
            _write_archive(apk, entries)
            with self.assertRaises(SystemExit):
                check_packaged_licenses.verify_archive(apk)

    def test_main_accepts_single_flavor_argument(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apk = root / "app/build/outputs/apk/github/release/app-github-release.apk"
            _write_archive(apk, _canonical_notices())
            exit_code = check_packaged_licenses.main(["github"], root=root)
            self.assertEqual(exit_code, 0)

    def test_main_accepts_explicit_archive_arguments(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apk = root / "trivia-1.2.1.apk"
            aab = root / "trivia-1.2.1.aab"
            _write_archive(apk, _canonical_notices())
            _write_archive(aab, _canonical_notices(prefix="base/"))
            exit_code = check_packaged_licenses.main(
                ["--archive", str(apk), "--archive", str(aab)],
                root=root,
            )
            self.assertEqual(exit_code, 0)

    def test_main_rejects_unknown_flavor(self) -> None:
        with self.assertRaises(SystemExit):
            check_packaged_licenses.main(["unknown"])

    def test_main_defaults_to_checking_both_flavors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for flavor in ("github", "play"):
                apk = root / f"app/build/outputs/apk/{flavor}/release/app-{flavor}-release.apk"
                _write_archive(apk, _canonical_notices())
            exit_code = check_packaged_licenses.main([], root=root)
            self.assertEqual(exit_code, 0)

    def test_main_rejects_missing_flavor_apk(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(SystemExit):
                check_packaged_licenses.main(["play"], root=Path(tmp))

    def test_main_rejects_missing_archive_path(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            missing = Path(tmp) / "does-not-exist.aab"
            with self.assertRaises(SystemExit):
                check_packaged_licenses.main(["--archive", str(missing)])

    def test_main_rejects_combining_archive_and_flavor(self) -> None:
        with self.assertRaises(SystemExit):
            check_packaged_licenses.main(["github", "--archive", "foo.apk"])


if __name__ == "__main__":
    unittest.main()
