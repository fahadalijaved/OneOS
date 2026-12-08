#!/usr/bin/env python3
"""Unit tests for switcher/patches/hyperos_doze_brightness.py."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PATCHER = ROOT / "switcher" / "patches" / "hyperos_doze_brightness.py"
MAKE_OVERLAYS = ROOT / "scripts" / "make-overlays.sh"
REL = Path("smali_classes2/com/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2.smali")

HYPEROS_SMALI = """\
.class Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;
.super Ljava/lang/Object;

.method private setDisplayBrightness(FF)V
    .locals 16

    :cond_4
    iget-object v0, v1, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->this$1:Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice;

    iget-object v0, v0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice;->this$0:Lcom/android/server/display/LocalDisplayAdapter;

    invoke-static {v0}, Lcom/android/server/display/LocalDisplayAdapter;->-$$Nest$fgetmLocalDisplayAdapterImpl(Lcom/android/server/display/LocalDisplayAdapter;)Lcom/android/server/display/LocalDisplayAdapterStub;

    move-result-object v0

    invoke-virtual {v0}, Lcom/android/server/display/LocalDisplayAdapterStub;->isAodNormalbrightness()Z

    move-result v0

    const/4 v12, 0x3

    const/4 v13, 0x1

    if-nez v0, :cond_7

    const-string v11, " : setting doze brightness: "

    goto :goto_8

    :cond_7
    move v11, v13

    :goto_8
    return-void
.end method

.method public run()V
    .locals 10

    :goto_2
    iget-boolean v3, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->val$brightnessChanged:Z

    if-eqz v3, :cond_a

    .line 1438
    const-string v3, "LocalDisplayAdapter"

    new-instance v4, Ljava/lang/StringBuilder;

    invoke-direct {v4}, Ljava/lang/StringBuilder;-><init>()V

    const-string/jumbo v8, "skip switch doze state! displayId:"

    invoke-static {v3, v4}, Landroid/util/Slog;->i(Ljava/lang/String;Ljava/lang/String;)I

    goto :goto_3

    :cond_a
    invoke-direct {p0, v4}, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->setDisplayState(I)V

    const/4 v0, 0x3

    :goto_3
    :cond_10
    iget v4, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->val$state:I

    if-eq v4, v0, :cond_11

    .line 1508
    iget v4, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->val$state:I

    invoke-direct {p0, v4}, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->setDisplayState(I)V

    .line 1510
    :cond_11
    return-void
.end method
"""

AOSP_SMALI = """\
.class Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;
.super Ljava/lang/Object;

.method private setDisplayBrightness(FF)V
    .locals 4
    return-void
.end method
"""


def run_patcher(tree):
    return subprocess.run(
        [sys.executable, str(PATCHER), str(tree)],
        capture_output=True,
        text=True,
    )


class TestHyperosDozeBrightness(unittest.TestCase):
    def test_patches_hyperos_and_preserves_v13(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / REL
            target.parent.mkdir(parents=True)
            target.write_text(HYPEROS_SMALI, encoding="utf-8")

            res = run_patcher(td)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(res.stdout.strip(), "smali_classes2")

            out = target.read_text(encoding="utf-8")
            self.assertNotIn("isAodNormalbrightness()Z", out)
            self.assertIn("const/4 v0, 0x1\n\n    const/4 v12, 0x3\n\n    const/4 v13, 0x1", out)
            self.assertNotIn("iget-boolean v3, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->val$brightnessChanged:Z", out)
            self.assertIn("const/4 v3, 0x0\n\n    if-eqz v3, :cond_a", out)
            self.assertIn("const-wide/16 v8, 0x64", out)
            self.assertIn("invoke-static {v8, v9}, Landroid/os/SystemClock;->sleep(J)V", out)
            self.assertIn(":oneos_no_doze_sleep", out)

            again = run_patcher(td)
            self.assertEqual(again.returncode, 0, again.stderr)
            self.assertEqual(again.stdout.strip(), "")

    def test_non_hyperos_left_alone(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / REL
            target.parent.mkdir(parents=True)
            target.write_text(AOSP_SMALI, encoding="utf-8")

            res = run_patcher(td)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(res.stdout.strip(), "")
            self.assertEqual(target.read_text(encoding="utf-8"), AOSP_SMALI)

    def test_missing_skip_anchor_fails_closed(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / REL
            target.parent.mkdir(parents=True)
            broken = HYPEROS_SMALI.replace("skip switch doze state! displayId:", "other log")
            target.write_text(broken, encoding="utf-8")

            res = run_patcher(td)
            self.assertNotEqual(res.returncode, 0)
            self.assertEqual(target.read_text(encoding="utf-8"), broken)

    def test_missing_final_state_anchor_fails_closed(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / REL
            target.parent.mkdir(parents=True)
            broken = HYPEROS_SMALI.replace("if-eq v4, v0, :cond_11", "if-ne v4, v0, :cond_11")
            target.write_text(broken, encoding="utf-8")

            res = run_patcher(td)
            self.assertNotEqual(res.returncode, 0)
            self.assertEqual(target.read_text(encoding="utf-8"), broken)

    def test_wired_in_make_overlays(self):
        text = MAKE_OVERLAYS.read_text(encoding="utf-8")
        self.assertIn("switcher/patches/hyperos_doze_brightness.py", text)


if __name__ == "__main__":
    unittest.main()
