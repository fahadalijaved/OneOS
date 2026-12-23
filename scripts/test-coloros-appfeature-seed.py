#!/usr/bin/env python3
"""Unit tests for OneOSAppFeatureSeed, OneOSUrccBridge thermal tuning, and oneos_switch.sh wiring."""
from pathlib import Path
import glob
import json
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def find_sdk():
    cand = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if cand and Path(cand).is_dir():
        return Path(cand)
    local = os.environ.get("LOCALAPPDATA")
    if local and (Path(local) / "Android/Sdk").is_dir():
        return Path(local) / "Android/Sdk"
    return Path("/opt/android-sdk")


class ColorOsAppFeatureSeedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sdk = find_sdk()
        platforms = sorted(cls.sdk.glob("platforms/*/android.jar"))
        if not platforms:
            raise unittest.SkipTest(f"no android.jar under {cls.sdk}")
        cls.android_jar = platforms[-1]

        dexdumps = sorted(cls.sdk.glob("build-tools/*/dexdump*"))
        if not dexdumps:
            raise unittest.SkipTest(f"no dexdump under {cls.sdk}")
        cls.dexdump = dexdumps[-1]

        cls.tmp_ctx = tempfile.TemporaryDirectory()
        cls.classes_dir = Path(cls.tmp_ctx.name) / "classes"
        cls.classes_dir.mkdir()
        subprocess.run(
            [
                "javac",
                "-nowarn",
                "--release",
                "17",
                "-classpath",
                str(cls.android_jar),
                "-d",
                str(cls.classes_dir),
                str(ROOT / "switcher/patches/OneOSAppFeatureSeed.java"),
                str(ROOT / "switcher/patches/OneOSUrccBridge.java"),
            ],
            check=True,
        )

    @classmethod
    def tearDownClass(cls):
        cls.tmp_ctx.cleanup()

    def run_dump(self, root_dir: Path, region: str = "IN", panoramic_aod: bool = False):
        sep = ";" if os.name == "nt" else ":"
        cp = f"{self.classes_dir}{sep}{self.android_jar}"
        cmd = ["java", "-classpath", cp, "OneOSAppFeatureSeed", "--root", str(root_dir), "--region", region, "--dump"]
        if panoramic_aod:
            cmd.append("--panoramic-aod")
        res = subprocess.run(cmd, check=True, capture_output=True, text=True, encoding="utf-8")
        rows = {}
        for line in res.stdout.splitlines():
            name, params, lists = line.split("\t")
            rows[name] = (
                None if params == "NULL" else params,
                None if lists == "NULL" else json.loads(lists),
            )
        return rows

    def test_priority_bom_stringlists_skip_keys_and_panoramic_aod(self):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stock = r / "my_stock/etc/extension"
            prod = r / "my_product/etc/extension"
            prod_in = prod / "IN"
            reg = r / "my_region/etc/extension"
            for d in (stock, prod, prod_in, reg):
                d.mkdir(parents=True)

            (stock / "com.oplus.app-features.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<extend_features>\n"
                '    <app_feature name="com.oplus.appcompat.texture_effect.Enable" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.systemui.enable_lightfeature_notificationshade" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.systemui.livealert_effect_light.enable" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.systemui.media_immersive_fullscreen" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.wallpapers.weather_mountain_wallpaper" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.battery.power_save_mode_tile" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.removed.later" args="boolean:true"/>\n'
                '    <app_feature name="os.tool.onetrace.default_enable" args="boolean:false"/>\n'
                '    <app_feature name="com.oplus.uxdesign.icons.host" args="String:https://stock.example.com"/>\n'
                "</extend_features>\n",
                encoding="utf-8",
            )

            # UTF-8 BOM + skipped uninstall feature
            (prod / "feature_os_app_uninstall.xml").write_bytes(
                b"\xef\xbb\xbf<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                b"<extend_features>\n"
                b'    <app_feature name="com.oplus.pm.custom_uninstall_apps" args="StringList:packages">\n'
                b'        <StringList name="packages" args="package=com.oplus.onet"/>\n'
                b"    </app_feature>\n"
                b'    <app_feature name="com.oplus.bom.survived" args="int:7"/>\n'
                b"</extend_features>\n"
            )

            # Hardware-probed battery features must be skipped while safe ones remain
            (prod / "feature_com.android.battery.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<extend_features>\n"
                '    <app_feature name="com.oplus.battery.life.mode.notificate" args="int:1"/>\n'
                '    <app_feature name="oplus.power.onwirelesscharger.support"/>\n'
                '    <app_feature name="os.charge.settings.wirelesschargingcoil.position" args="float:0.383"/>\n'
                "</extend_features>\n",
                encoding="utf-8",
            )

            # Non-appfeature oplus-config XML must be ignored cleanly
            (prod / "feature_app_function.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<oplus-config>\n"
                '    <oplus-feature name="oplus.software.enable.appfunction"/>\n'
                "</oplus-config>\n",
                encoding="utf-8",
            )

            (prod / "feature_uxdesign.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<extend_features>\n"
                '    <app_feature name="com.oplus.uxdesign.icons.host" args="String:https://gui-server-eu.allawnos.com"/>\n'
                '    <app_feature name="oplus_default_app_parameter" args="StringList:place_packages">\n'
                '        <StringList name="place_packages" args="first=1;second=2"/>\n'
                "    </app_feature>\n"
                "</extend_features>\n",
                encoding="utf-8",
            )

            (prod_in / "appfeature.country.dynamic_features.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<extend_features>\n"
                '    <app_feature name="oplus.call.summary.support_languages" args="StringList:language">\n'
                '        <StringList name="language" args="hi"/>\n'
                '        <StringList name="language" args="en"/>\n'
                "    </app_feature>\n"
                "</extend_features>\n",
                encoding="utf-8",
            )

            (reg / "com.oplus.app-features.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<extend_features>\n"
                '    <unavailable_app_feature name="com.oplus.removed.later"/>\n'
                '    <app_feature name="com.oplus.uxdesign.icons.host" args="String:https://gui-server-in.allawnos.com"/>\n'
                '    <app_feature name="com.oplus.wallpapers.online_wallpaper.host" args="String:https://module-dist-in.allawnos.com"/>\n'
                '    <app_feature name="com.oplus.systemui.fluid_seeding_settings_for_ex"/>\n'
                '    <app_feature name="com.oplus.pantanal.ums.is_support_group_card" args="boolean:true"/>\n'
                '    <app_feature name="com.oplus.smartanalysis.rule_server_host" args="String:iwisdom-apps-in.allawnos.com"/>\n'
                '    <app_feature name="os.tool.onetrace.default_enable" args="boolean:true"/>\n'
                "</extend_features>\n",
                encoding="utf-8",
            )

            rows = self.run_dump(r, region="IN", panoramic_aod=False)
            self.assertEqual(("boolean:true", None), rows["com.oplus.appcompat.texture_effect.Enable"])
            self.assertEqual(("boolean:true", None), rows["com.oplus.systemui.enable_lightfeature_notificationshade"])
            self.assertEqual(("boolean:true", None), rows["com.oplus.systemui.livealert_effect_light.enable"])
            self.assertEqual(("boolean:true", None), rows["com.oplus.systemui.media_immersive_fullscreen"])
            self.assertEqual(("boolean:true", None), rows["com.oplus.wallpapers.weather_mountain_wallpaper"])
            self.assertEqual(("String:https://module-dist-in.allawnos.com", None), rows["com.oplus.wallpapers.online_wallpaper.host"])
            self.assertEqual(("String:https://gui-server-in.allawnos.com", None), rows["com.oplus.uxdesign.icons.host"])
            self.assertEqual(("boolean:false", None), rows["os.tool.onetrace.default_enable"])
            self.assertEqual(("int:7", None), rows["com.oplus.bom.survived"])
            self.assertEqual(("int:1", None), rows["com.oplus.battery.life.mode.notificate"])
            self.assertEqual(("StringList:place_packages", ["first=1", "second=2"]), rows["oplus_default_app_parameter"])
            self.assertEqual(("StringList:language", ["hi", "en"]), rows["oplus.call.summary.support_languages"])

            self.assertNotIn("com.oplus.removed.later", rows)
            self.assertNotIn("com.oplus.systemui.fluid_seeding_settings_for_ex", rows)
            self.assertNotIn("com.oplus.pantanal.ums.is_support_group_card", rows)
            self.assertNotIn("com.oplus.smartanalysis.rule_server_host", rows)
            self.assertNotIn("com.oplus.pm.custom_uninstall_apps", rows)
            self.assertNotIn("com.oplus.battery.power_save_mode_tile", rows)
            self.assertNotIn("oplus.power.onwirelesscharger.support", rows)
            self.assertNotIn("os.charge.settings.wirelesschargingcoil.position", rows)
            self.assertNotIn("com.oplus.systemui.panoramic_aod.enable", rows)
            self.assertNotIn("com.coloros.gamesettings.support", rows)

            (r / "my_stock/etc/sys_gamespace_gamesettings_fallback.xml").write_text("<xml/>\n", encoding="utf-8")
            rows_pano = self.run_dump(r, region="IN", panoramic_aod=True)
            self.assertEqual(("boolean:true", None), rows_pano["com.oplus.systemui.panoramic_aod.enable"])
            self.assertEqual(("boolean:true", None), rows_pano["com.coloros.gamesettings.support"])

    def test_forbidden_keys_trigger_reseed_and_are_purged_from_existing_db(self):
        helper = Path(self.tmp_ctx.name) / "MergeCheck.java"
        helper.write_text(
            "import java.util.*;\n"
            "public class MergeCheck {\n"
            "  public static void main(String[] a) {\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> merged = new LinkedHashMap<>();\n"
            "    merged.put(\"k1\", new OneOSAppFeatureSeed.FeatureEntry(\"k1\", \"boolean:true\", null));\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> existing = new LinkedHashMap<>(merged);\n"
            "    existing.put(\"oplus.power.onwirelesscharger.support\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"oplus.power.onwirelesscharger.support\", null, null));\n"
            "    if (!OneOSAppFeatureSeed.allMatched(merged, existing)) throw new AssertionError(\"clean existing should match\");\n"
            "    existing.put(\"com.oplus.battery.power_save_mode_tile\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"com.oplus.battery.power_save_mode_tile\", \"boolean:true\", null));\n"
            "    existing.put(\"com.oplus.pantanal.ums.is_support_group_card\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"com.oplus.pantanal.ums.is_support_group_card\", \"boolean:true\", null));\n"
            "    existing.put(\"com.oplus.systemui.fluid_seeding_settings_for_ex\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"com.oplus.systemui.fluid_seeding_settings_for_ex\", null, null));\n"
            "    if (OneOSAppFeatureSeed.allMatched(merged, existing)) throw new AssertionError(\"forbidden key must force reseed\");\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> out = OneOSAppFeatureSeed.mergeWithExisting(merged, existing);\n"
            "    if (out.containsKey(\"com.oplus.battery.power_save_mode_tile\")) throw new AssertionError(\"forbidden key not purged\");\n"
            "    if (out.containsKey(\"com.oplus.pantanal.ums.is_support_group_card\")) throw new AssertionError(\"pantanal key not purged\");\n"
            "    if (out.containsKey(\"com.oplus.systemui.fluid_seeding_settings_for_ex\")) throw new AssertionError(\"fluid_seeding key not purged\");\n"
            "    if (!out.containsKey(\"oplus.power.onwirelesscharger.support\")) throw new AssertionError(\"dynamic key lost\");\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> snap = new LinkedHashMap<>();\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> dynSrc = new LinkedHashMap<>(existing);\n"
            "    dynSrc.put(\"com.oplus.fullscene_plc_charge.support\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"com.oplus.fullscene_plc_charge.support\", \"boolean:true\", null));\n"
            "    OneOSAppFeatureSeed.snapshotDynamicKeys(dynSrc, snap);\n"
            "    if (snap.containsKey(\"k1\") || snap.containsKey(\"com.oplus.battery.power_save_mode_tile\"))\n"
            "      throw new AssertionError(\"non-dynamic key leaked into snapshot\");\n"
            "    if (!snap.containsKey(\"com.oplus.fullscene_plc_charge.support\")\n"
            "        || !snap.containsKey(\"oplus.power.onwirelesscharger.support\"))\n"
            "      throw new AssertionError(\"dynamic keys missing from snapshot\");\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> wiped = new LinkedHashMap<>();\n"
            "    wiped.put(\"oplus.power.onwirelesscharger.support\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"oplus.power.onwirelesscharger.support\", \"boolean:false\", null));\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> restored = OneOSAppFeatureSeed.mergeWithPreservedDynamic(merged, wiped, snap);\n"
            "    if (!\"boolean:true\".equals(restored.get(\"com.oplus.fullscene_plc_charge.support\").parameters))\n"
            "      throw new AssertionError(\"snapshot dynamic key not restored across wipe\");\n"
            "    if (!\"boolean:false\".equals(restored.get(\"oplus.power.onwirelesscharger.support\").parameters))\n"
            "      throw new AssertionError(\"fresher existing dynamic key must win\");\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> noWireless = new LinkedHashMap<>(merged);\n"
            "    noWireless.put(\"com.oplus.fullscene_plc_charge.support\",\n"
            "        new OneOSAppFeatureSeed.FeatureEntry(\"com.oplus.fullscene_plc_charge.support\", \"boolean:true\", null));\n"
            "    if (!OneOSAppFeatureSeed.allMatched(merged, noWireless))\n"
            "      throw new AssertionError(\"noWireless should match merged\");\n"
            "    OneOSAppFeatureSeed.snapshotDynamicKeys(noWireless, snap);\n"
            "    if (snap.containsKey(\"oplus.power.onwirelesscharger.support\"))\n"
            "      throw new AssertionError(\"removed wireless key must drop from snapshot\");\n"
            "    Map<String, OneOSAppFeatureSeed.FeatureEntry> afterRemoval = OneOSAppFeatureSeed.mergeWithPreservedDynamic(merged, new LinkedHashMap<>(), snap);\n"
            "    if (afterRemoval.containsKey(\"oplus.power.onwirelesscharger.support\"))\n"
            "      throw new AssertionError(\"removed wireless key must not be re-added\");\n"
            "    if (!afterRemoval.containsKey(\"com.oplus.fullscene_plc_charge.support\"))\n"
            "      throw new AssertionError(\"remaining dynamic key should be preserved\");\n"
            "    System.out.println(\"MERGE_OK\");\n"
            "  }\n"
            "}\n",
            encoding="utf-8",
        )
        sep = ";" if os.name == "nt" else ":"
        cp = f"{self.classes_dir}{sep}{self.android_jar}"
        subprocess.run(["javac", "-nowarn", "--release", "17", "-classpath", cp, "-d", str(self.classes_dir), str(helper)], check=True)
        res = subprocess.run(["java", "-classpath", cp, "MergeCheck"], check=True, capture_output=True, text=True)
        self.assertEqual("MERGE_OK", res.stdout.strip())

    def test_shipped_dex_passes_check_dex_and_contains_seeder_and_urcc(self):
        dex_path = ROOT / "switcher/assets/OneOSEdmStub.dex"
        self.assertTrue(dex_path.is_file())
        out = subprocess.check_output([str(self.dexdump), "-f", str(dex_path)], stderr=subprocess.DEVNULL).decode("utf-8", "replace")
        self.assertIn("LOneOSAppFeatureSeed;", out)
        self.assertIn("LOneOSUrccBridge;", out)
        self.assertIn("LOneOSScreenWatch;", out)

        with tempfile.TemporaryDirectory() as td:
            jar = Path(td) / "edm.jar"
            with zipfile.ZipFile(jar, "w") as zf:
                zf.write(dex_path, "classes.dex")
            env = {**os.environ, "ANDROID_HOME": str(self.sdk)}
            subprocess.run([sys.executable, "-I", str(ROOT / "scripts/check-dex.py"), str(jar)], env=env, check=True)

    def test_urcc_wake_clock_and_ripple_tiers(self):
        helper = Path(self.tmp_ctx.name) / "UrccCheck.java"
        helper.write_text(
            "import java.lang.reflect.*;\n"
            "public class UrccCheck {\n"
            "  public static void main(String[] a) throws Exception {\n"
            "    for (int id : new int[]{38, 41, 225, 432, 445, 460, 512}) {\n"
            "      if (OneOSUrccBridge.mapEventToTier(id) != 1) throw new AssertionError(\"tier!=\" + id);\n"
            "      if (!OneOSUrccBridge.isWakeEventId(id)) throw new AssertionError(\"wake!=\" + id);\n"
            "    }\n"
            "    for (int id : new int[]{50, 75, 446}) {\n"
            "      if (OneOSUrccBridge.mapEventToTier(id) != 2) throw new AssertionError(\"anim!=\" + id);\n"
            "    }\n"
            "    if (OneOSUrccBridge.mapEventToTier(413) != 0) throw new AssertionError(\"413 must stay unboosted\");\n"
            "    Class<?> prCls = Class.forName(\"OneOSUrccBridge$ParsedRequest\");\n"
            "    Constructor<?> ctor = prCls.getDeclaredConstructor();\n"
            "    ctor.setAccessible(true);\n"
            "    Method ign = OneOSUrccBridge.class.getDeclaredMethod(\"shouldIgnoreRequest\", prCls);\n"
            "    ign.setAccessible(true);\n"
            "    Object r1 = ctor.newInstance();\n"
            "    prCls.getDeclaredField(\"eventId\").setInt(r1, 225);\n"
            "    prCls.getDeclaredField(\"pkgName\").set(r1, \"systemui_ripple\");\n"
            "    prCls.getDeclaredField(\"identity\").set(r1, \"OsenseHelperImpl\");\n"
            "    if ((Boolean) ign.invoke(null, r1)) throw new AssertionError(\"systemui_ripple event 225 must not be ignored\");\n"
            "    Object r2 = ctor.newInstance();\n"
            "    prCls.getDeclaredField(\"eventId\").setInt(r2, 225);\n"
            "    prCls.getDeclaredField(\"pkgName\").set(r2, \"com.example.other\");\n"
            "    prCls.getDeclaredField(\"identity\").set(r2, \"OsenseHelperImpl\");\n"
            "    if (!(Boolean) ign.invoke(null, r2)) throw new AssertionError(\"non-ripple event 225 must be ignored\");\n"
            "    System.out.println(\"URCC_OK\");\n"
            "  }\n"
            "}\n",
            encoding="utf-8",
        )
        sep = ";" if os.name == "nt" else ":"
        cp = f"{self.classes_dir}{sep}{self.android_jar}"
        subprocess.run(["javac", "-nowarn", "--release", "17", "-classpath", cp, "-d", str(self.classes_dir), str(helper)], check=True)
        res = subprocess.run(["java", "-classpath", cp, "UrccCheck"], check=True, capture_output=True, text=True)
        self.assertEqual("URCC_OK", res.stdout.strip())

    def test_switch_wiring_and_lf_line_endings(self):
        for rel in (
            "switcher/patches/OneOSEdmStub.java",
            "switcher/patches/OneOSTspOpt.java",
            "switcher/patches/OneOSAppFeatureSeed.java",
            "switcher/patches/OneOSUrccBridge.java",
            "switcher/patches/OneOSScreenWatch.java",
            "switcher/patches/OneOSFpTouch.java",
            "switcher/patches/build_edm_stub.sh",
            "switcher/assets/oneos_switch.sh",
            "switcher/assets/return_to_oneui.sh",
            "switcher/assets/guest_start.sh",
            "switcher/assets/guest_prepare.sh",
            "scripts/coloros-wallpapers-flux-patch.py",
            "scripts/coloros-systemui-fod-move-patch.py",
            "scripts/test-coloros-systemui-fod-move-patch.py",
            "scripts/coloros-keyguard-redone-patch.py",
            "scripts/test-coloros-keyguard-redone-patch.py",
            "scripts/test-hover-prox-patch.py",
        ):
            raw = (ROOT / rel).read_bytes()
            self.assertNotIn(b"\r", raw, f"CR byte found in {rel}")

        af_java = (ROOT / "switcher/patches/OneOSAppFeatureSeed.java").read_text(encoding="utf-8")
        self.assertIn("pt.length == 7", af_java)
        self.assertIn("runWatch(", af_java)

        edm_java = (ROOT / "switcher/patches/OneOSEdmStub.java").read_text(encoding="utf-8")
        self.assertIn("--app-features", edm_java)
        self.assertIn("OneOSAppFeatureSeed.runWatch(guest)", edm_java)

        sw = (ROOT / "switcher/assets/oneos_switch.sh").read_text(encoding="utf-8")
        self.assertIn("OneOSAppFeatureSeed", sw)
        self.assertIn("--app-features", sw)
        self.assertIn("oneos_oplus_appfeatures.sh", sw)
        self.assertIn("qs_settings_fluid_glass_switch 3", sw)
        self.assertIn("oneos_exynos_steady.sh", sw)
        self.assertIn("pgrep -f OneOSUrccBridge", sw)
        self.assertIn("debug.oplus.systrace_enhance false", sw)
        self.assertIn("com.oplus.onetrace", sw)
        self.assertIn("charge_bridge.active", sw)
        self.assertIn("battery_health_current_test_mode 1", sw)
        self.assertIn("show_fingerprint_when_screen_off 1", sw)
        for tag in ("DatabaseUtils", "System.err", "SemCarrierFeature", "OplusStorageManagerFeature", "OplusGtxController"):
            self.assertIn(tag, sw)

        ret = (ROOT / "switcher/assets/return_to_oneui.sh").read_text(encoding="utf-8")
        self.assertIn("charge_bridge.active", ret)

        gp = (ROOT / "switcher/assets/guest_prepare.sh").read_text(encoding="utf-8")
        self.assertIn('"[ "$HOST_MEM_KB" -lt 11000000 ]"'[1:-1], gp)
        self.assertIn("ColorOS preload features skipped for", gp)
        self.assertIn("oplus.software.clipboard_notify_enabled", gp)
        self.assertIn("ointent_token.json", gp)
        self.assertIn("dexopt-ui: AppFeature check before UI restart", gp)


if __name__ == "__main__":
    unittest.main()
