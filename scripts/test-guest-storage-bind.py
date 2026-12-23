#!/usr/bin/env python3
"""Tests for guest root /storage mount propagation and WebUI file chooser."""

import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GUEST_START = ROOT / "switcher" / "assets" / "guest_start.sh"
MODULE_WEB = ROOT / "app-android" / "guest" / "src" / "main" / "kotlin" / "com" / "fahadali" / "oneos" / "guest" / "ModuleWebActivity.kt"


class GuestStorageBindTests(unittest.TestCase):
    def _extract_storage_block(self) -> str:
        text = GUEST_START.read_text(encoding="utf-8")
        lines = text.splitlines()
        start = None
        end = None
        for idx, line in enumerate(lines):
            if line.strip().startswith("# Match init.rc"):
                start = idx
            elif start is not None and "$BB mount --bind /data/media/0 /mnt/user/0/emulated/0" in line:
                end = idx
                break
        self.assertIsNotNone(start, "Missing '# Match init.rc' storage block in guest_start.sh")
        self.assertIsNotNone(end, "Missing trailing /mnt/user/0/emulated/0 bind in guest_start.sh")
        return "\n".join(lines[start : end + 1]) + "\n"

    def test_guest_start_binds_storage_from_mnt_user_0(self) -> None:
        text = GUEST_START.read_text(encoding="utf-8")
        self.assertIn("$BB mount --make-shared /mnt", text)
        self.assertIn("mkdir -p /mnt/user/0/self /mnt/user/0/emulated/0", text)
        self.assertIn("if $BB mount --rbind /mnt/user/0 /storage 2>/dev/null; then", text)
        self.assertIn("$BB mount --make-rslave /storage 2>/dev/null || true", text)
        self.assertNotIn("tmpfs /mnt/user/0", text)

        block = self._extract_storage_block()
        self.assertRegex(
            block,
            re.compile(r"\nelse\n\s+\$BB mount -t tmpfs tmpfs /storage", re.MULTILINE),
        )

    def test_guest_start_storage_block_behavior_via_sh(self) -> None:
        if not Path("/bin/sh").is_file():
            self.skipTest("/bin/sh is not present on this host")

        block = self._extract_storage_block()
        for rbind_rc, expected_calls in (
            (
                0,
                [
                    "mount --rbind {T}/mnt/user/0 {T}/storage",
                    "mount --make-rslave {T}/storage",
                    "mount --bind {T}/data/media/0 {T}/mnt/user/0/emulated/0",
                ],
            ),
            (
                1,
                [
                    "mount --rbind {T}/mnt/user/0 {T}/storage",
                    "mount -t tmpfs tmpfs {T}/storage",
                    "mount --bind {T}/data/media/0 {T}/storage/emulated/0",
                    "mount --bind {T}/data/media/0 {T}/mnt/user/0/emulated/0",
                ],
            ),
        ):
            with self.subTest(rbind_rc=rbind_rc), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                (root / "mnt" / "user" / "0").mkdir(parents=True)
                (root / "storage").mkdir(parents=True)
                (root / "data" / "media" / "0").mkdir(parents=True)
                log_file = root / "calls.log"
                bb = root / "bb"
                bb.write_text(
                    "#!/bin/sh\n"
                    'echo "$*" >> "$LOG_FILE"\n'
                    'if [ "$1" = "mount" ] && [ "$2" = "--rbind" ]; then\n'
                    f"    exit {rbind_rc}\n"
                    "fi\n"
                    "exit 0\n",
                    encoding="utf-8",
                )
                os.chmod(bb, 0o755)

                rewritten = (
                    block.replace("/mnt/user/0", f"{root}/mnt/user/0")
                    .replace("/storage", f"{root}/storage")
                    .replace("/data/media/0", f"{root}/data/media/0")
                )
                script = root / "run.sh"
                script.write_text(f"#!/bin/sh\nBB={bb}\n{rewritten}", encoding="utf-8")

                env = os.environ.copy()
                env["LOG_FILE"] = str(log_file)
                proc = subprocess.run(
                    ["/bin/sh", str(script)],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr)
                actual = log_file.read_text(encoding="utf-8").splitlines()
                expected = [line.format(T=str(root)) for line in expected_calls]
                self.assertEqual(actual, expected)
                if rbind_rc == 0:
                    self.assertFalse(any("tmpfs" in c for c in actual), actual)

    def test_module_web_activity_has_file_chooser_and_preserves_sandbox(self) -> None:
        text = MODULE_WEB.read_text(encoding="utf-8")
        self.assertIn("override fun onShowFileChooser(", text)
        self.assertIn("ActivityResultContracts.StartActivityForResult()", text)
        self.assertIn("allowFileAccess = false", text)
        self.assertIn("allowContentAccess = false", text)
        ondestroy_idx = text.find("override fun onDestroy()")
        self.assertNotEqual(ondestroy_idx, -1)
        self.assertIn("fileCallback?.onReceiveValue(null)", text[ondestroy_idx:])


if __name__ == "__main__":
    unittest.main()
