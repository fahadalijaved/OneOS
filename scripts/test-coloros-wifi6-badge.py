#!/usr/bin/env python3
"""Unit tests for ColorOS Wi-Fi 6 feature injection and Wi-Fi version badge default seeding."""
from pathlib import Path
import os
import shutil
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PREPARE_SRC = (ROOT / "switcher/assets/guest_prepare.sh").read_text(encoding="utf-8")
SWITCH_SRC = (ROOT / "switcher/assets/oneos_switch.sh").read_text(encoding="utf-8")

FIND_DECL = (
    "    find_oplus_feature_decl() {\n"
    + PREPARE_SRC.split("    find_oplus_feature_decl() {\n", 1)[1].split(
        "    RRF=oplus.software.display.dynamic_fps_switch\n", 1
    )[0]
)
W6_BLOCK = (
    "    W6F=oplus.software.wlan.wifi6\n"
    + PREPARE_SRC.split("    W6F=oplus.software.wlan.wifi6\n", 1)[1].split(
        "    # OplusClipboardNotifyManager", 1
    )[0]
)
UIA_W6_START = '            if [ $GUEST_OPLUS = 1 ] && [ \\"\\${ONEOS_GUEST_WIFI_VERSION_ICON:-1}\\" = 1 ]; then\n'
UIA_W6_BLOCK = UIA_W6_START + SWITCH_SRC.split(UIA_W6_START, 1)[1].split(
    "            setprop service.bootanim.exit 1", 1
)[0]

FEATURE = "oplus.software.wlan.wifi6"


def find_sh():
    sh = shutil.which("sh")
    if not sh and os.name == "nt":
        cand = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git/usr/bin/sh.exe"
        if cand.is_file():
            sh = str(cand)
    return sh


SH = find_sh()


class ColorOsWifi6BadgeTest(unittest.TestCase):
    def run_prepare_block(self, added="x.first", feat_xml="", catalogue=None, link_catalogue=False, env=None):
        if not SH:
            self.skipTest("a POSIX shell is not installed")
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            rootfs = r / "rootfs"
            feat = rootfs / "system_ext/etc/permissions/com.oplus.features_config.xml"
            feat.parent.mkdir(parents=True)
            feat.write_text(
                feat_xml or "<oplus-config>\n</oplus-config>\n",
                encoding="utf-8",
            )
            if catalogue is not None:
                cpath = rootfs / catalogue
                cpath.parent.mkdir(parents=True, exist_ok=True)
                xml_body = f'<oplus-config>\n    <oplus-feature name="{FEATURE}"/>\n</oplus-config>\n'
                if link_catalogue:
                    target = r / "linked_feature.xml"
                    target.write_text(xml_body, encoding="utf-8")
                    cpath.symlink_to(target)
                else:
                    cpath.write_text(xml_body, encoding="utf-8")
            script = f'ADDED="{added}"\n{FIND_DECL}\n{W6_BLOCK}\necho "ADDED=$ADDED"\n'
            run = subprocess.run(
                [SH, "-c", script],
                check=True,
                capture_output=True,
                text=True,
                env={
                    **os.environ,
                    "ROOTFS": str(rootfs),
                    "FEAT": str(feat),
                    **(env or {}),
                },
            )
            self.assertEqual("", run.stderr)
            lines = run.stdout.splitlines()
            return lines[:-1], lines[-1][len("ADDED=") :].split()

    def run_uia_block(self, get_value, guest_oplus="1", env=None):
        if not SH:
            self.skipTest("a POSIX shell is not installed")
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            bin_dir = r / "bin"
            bin_dir.mkdir()
            calls_log = r / "settings_calls.log"

            # Stub timeout and nsenter so the generated UIA snippet invokes a fake settings handler.
            timeout_bin = bin_dir / "timeout"
            timeout_bin.write_text(
                "#!/bin/sh\nshift\nexec \"$@\"\n",
                encoding="utf-8",
            )
            timeout_bin.chmod(timeout_bin.stat().st_mode | stat.S_IXUSR)

            nsenter_bin = bin_dir / "nsenter"
            nsenter_bin.write_text(
                f"""#!/bin/sh
# Expected form: nsenter -t $PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings <op> <tbl> <key> [val]
while [ $# -gt 0 ]; do
    case "$1" in
        */settings|settings) shift; break ;;
        *) shift ;;
    esac
done
op="$1"; tbl="$2"; key="$3"; val="$4"
printf '%s %s %s %s\\n' "$op" "$tbl" "$key" "$val" >> "{calls_log.as_posix()}"
if [ "$op" = get ]; then
    printf '%s' "$MOCK_GET_VALUE"
fi
exit "${{MOCK_PUT_RC:-0}}"
""",
                encoding="utf-8",
            )
            nsenter_bin.chmod(nsenter_bin.stat().st_mode | stat.S_IXUSR)

            gen_script = r / "generate.sh"
            out_script = r / "uia_snippet.sh"
            # Reproduce oneos_switch.sh's UIA="..." + cat <<UIAEOF emission verbatim.
            gen_script.write_text(
                f"""#!/bin/sh
GUEST_OPLUS="{guest_oplus}"
BB=""
UIA="
{UIA_W6_BLOCK}"
cat > "{out_script.as_posix()}" <<UIAEOF
$UIA
UIAEOF
""",
                encoding="utf-8",
            )
            run_env = {
                **os.environ,
                "PATH": f"{bin_dir.as_posix()}:{os.environ.get('PATH', '')}",
                "MOCK_GET_VALUE": get_value,
                **(env or {}),
            }
            subprocess.run([SH, str(gen_script)], check=True, env=run_env)
            exec_run = subprocess.run(
                [SH, "-c", f'PID=4321\n. "{out_script.as_posix()}"\n'],
                check=True,
                capture_output=True,
                text=True,
                env=run_env,
            )
            self.assertEqual("", exec_run.stderr)
            calls = calls_log.read_text(encoding="utf-8").splitlines() if calls_log.is_file() else []
            return exec_run.stdout.splitlines(), calls

    def test_lf_line_endings(self):
        for rel in (
            "switcher/assets/guest_prepare.sh",
            "switcher/assets/oneos_switch.sh",
            "scripts/test-coloros-wifi6-badge.py",
        ):
            raw = (ROOT / rel).read_bytes()
            self.assertNotIn(b"\r", raw, f"CR byte found in {rel}")

    def test_wifi6_feature_added_from_product_and_extension_catalogues(self):
        for cat in (
            "my_product/etc/permissions/com.oplus.product.connectivity.common.features.xml",
            "my_product/etc/extension/com.oplus.oplus-feature.xml",
        ):
            with self.subTest(catalogue=cat):
                lines, added = self.run_prepare_block(catalogue=cat)
                self.assertEqual(["x.first", FEATURE], added)
                self.assertEqual([f"ColorOS Wi-Fi 6 feature: on (declared in /{cat})"], lines)

    def test_wifi6_feature_skips_symlinks_missing_existing_and_override(self):
        lines, added = self.run_prepare_block()
        self.assertEqual(([], ["x.first"]), (lines, added))

        if os.name != "nt":
            lines, added = self.run_prepare_block(
                catalogue="my_product/etc/permissions/com.oplus.product.connectivity.common.features.xml",
                link_catalogue=True,
            )
            self.assertEqual(([], ["x.first"]), (lines, added))

        lines, added = self.run_prepare_block(
            added=f"x.first {FEATURE}",
            catalogue="my_product/etc/permissions/com.oplus.product.connectivity.common.features.xml",
        )
        self.assertEqual(([], ["x.first", FEATURE]), (lines, added))

        lines, added = self.run_prepare_block(
            feat_xml=f'<oplus-config>\n    <oplus-feature name="{FEATURE}"/>\n</oplus-config>\n',
            catalogue="my_product/etc/permissions/com.oplus.product.connectivity.common.features.xml",
        )
        self.assertEqual(["x.first"], added)
        self.assertEqual(1, len(lines))
        self.assertIn("already declared", lines[0])

        lines, added = self.run_prepare_block(
            catalogue="my_product/etc/permissions/com.oplus.product.connectivity.common.features.xml",
            env={"ONEOS_GUEST_WIFI6_FEATURE": "0"},
        )
        self.assertEqual(["x.first"], added)
        self.assertEqual(["ColorOS Wi-Fi 6 feature: left off (ONEOS_GUEST_WIFI6_FEATURE=0)"], lines)

    def test_uia_seeds_wifi_version_icon_only_when_unset_null(self):
        lines, calls = self.run_uia_block("null\r")
        self.assertEqual(
            [
                "get global wifi_use_technical_standard_icons_switch_on ",
                "put global wifi_use_technical_standard_icons_switch_on 1",
            ],
            calls,
        )
        self.assertEqual(
            ["[UI Activator] ColorOS Wi-Fi version badge: wifi_use_technical_standard_icons_switch_on=1 (default)"],
            lines,
        )

    def test_uia_preserves_user_zero_one_empty_and_kill_switches(self):
        for val in ("0", "1", ""):
            with self.subTest(val=val):
                lines, calls = self.run_uia_block(val)
                self.assertEqual(["get global wifi_use_technical_standard_icons_switch_on "], calls)
                self.assertEqual([], lines)

        lines, calls = self.run_uia_block("null", guest_oplus="0")
        self.assertEqual(([], []), (lines, calls))

        lines, calls = self.run_uia_block("null", env={"ONEOS_GUEST_WIFI_VERSION_ICON": "0"})
        self.assertEqual(([], []), (lines, calls))

    def test_full_uia_block_expands_cleanly_and_passes_sh_syntax(self):
        if not SH:
            self.skipTest("a POSIX shell is not installed")
        uia_assign = 'UIA="\n' + SWITCH_SRC.split('UIA="\n', 1)[1].split(
            '\ncat > "$STAGE/tmp/ui_activator.sh" <<UIAEOF', 1
        )[0]
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / "stage"
            (stage / "tmp").mkdir(parents=True)
            bin_dir = r / "bin"
            bin_dir.mkdir()
            gp = bin_dir / "getprop"
            gp.write_text("#!/bin/sh\necho r12s\n", encoding="utf-8")
            gp.chmod(gp.stat().st_mode | stat.S_IXUSR)

            gen = r / "expand_uia.sh"
            out = stage / "tmp/ui_activator.sh"
            gen.write_text(
                "\n".join(
                    [
                        "#!/bin/sh",
                        f'STAGE="{stage.as_posix()}"',
                        "BB=/bin/true RP=/bin/true",
                        "GUEST_OPLUS=1 GUEST_ONEUI=0 GUEST_FOLD_FORM=0 GUEST_ORR_DYN=1 GUEST_REFRESH=120.0 GUEST_HIGH_ORR=3",
                        "GUEST_AOSP_SYSUI=0 GUEST_BLUR=0 GUEST_DENSITY=450 GUEST_MIUI=0 GUEST_OXYGEN=0 GUEST_P18=0",
                        "GUEST_POSTURE_LIVE=0 GUEST_RESTORE_HW_DEF=0 GUEST_VIVO=0",
                        "HOST_5G=1 HOST_TAB_S9_FE=0 HOST_WIFI_ONLY=0 HDH=92 WIFI_VERBOSE=0",
                        uia_assign,
                        f'cat > "{out.as_posix()}" <<UIAEOF',
                        "$UIA",
                        "UIAEOF",
                        "",
                    ]
                ),
                encoding="utf-8",
            )
            env = {**os.environ, "PATH": f"{bin_dir.as_posix()}:{os.environ.get('PATH', '')}"}
            res = subprocess.run([SH, str(gen)], capture_output=True, text=True, env=env)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual("", res.stderr, f"UIA expansion executed unintended shell command: {res.stderr}")
            self.assertEqual("", res.stdout)
            text = out.read_text(encoding="utf-8")
            self.assertIn("wifi_use_technical_standard_icons_switch_on", text)
            self.assertIn("guest_boot_done", text)
            chk = subprocess.run([SH, "-n", str(out)], capture_output=True, text=True)
            self.assertEqual(0, chk.returncode, chk.stderr)
            self.assertEqual("", chk.stderr)


if __name__ == "__main__":
    unittest.main()
