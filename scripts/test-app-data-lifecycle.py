#!/usr/bin/env python3
"""Regression tests for guest app-data lifecycle, clear data/cache, and uninstall cleanup."""

import glob
import os
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / 'switcher' / 'assets'
PATCHES = ROOT / 'switcher' / 'patches'
GUEST_PREPARE = ASSETS / 'guest_prepare.sh'
ONEOS_SWITCH = ASSETS / 'oneos_switch.sh'
EDM_DEX = ASSETS / 'OneOSEdmStub.dex'
APP_DATA_JAVA = PATCHES / 'OneOSAppDataWatch.java'


def slice_block(text: str, start: str, end: str) -> str:
    i = text.find(start)
    if i < 0:
        raise AssertionError(f'missing start marker: {start!r}')
    j = text.find(end, i + len(start))
    if j < 0:
        raise AssertionError(f'missing end marker: {end!r}')
    return text[i:j]


def find_android_jar() -> Path | None:
    candidates = [
        os.environ.get('ANDROID_HOME', ''),
        os.environ.get('ANDROID_SDK_ROOT', ''),
    ]
    local_app = os.environ.get('LOCALAPPDATA', '')
    if local_app:
        candidates.append(os.path.join(local_app, 'Android', 'Sdk'))
    candidates.extend([
        os.path.expanduser('~/AppData/Local/Android/Sdk'),
        '/opt/android-sdk',
        os.path.expanduser('~/Android/Sdk'),
    ])
    for sdk in candidates:
        if not sdk:
            continue
        jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if jars:
            return Path(jars[-1])
    return None


def find_java_tools() -> tuple[str, str] | None:
    javac = shutil.which('javac')
    java = shutil.which('java')
    if javac and java:
        return javac, java
    for base_glob in (
        'C:/Program Files/Java/jdk-*/bin',
        '/mnt/c/Program Files/Java/jdk-*/bin',
    ):
        for bindir in sorted(glob.glob(base_glob), reverse=True):
            for ext in ('', '.exe'):
                jc = os.path.join(bindir, 'javac' + ext)
                jv = os.path.join(bindir, 'java' + ext)
                if os.path.isfile(jc) and os.path.isfile(jv):
                    return jc, jv
    return None


def to_tool_path(p: Path | str, tool: str) -> str:
    s = str(p)
    if tool.lower().endswith('.exe') and os.name != 'nt':
        res = subprocess.run(['wslpath', '-w', s], check=True, capture_output=True, text=True)
        return res.stdout.strip()
    return s


JAVA_TEST_HARNESS = r"""
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public class TestOneOSAppDataWatch {
    static final class MockFsOps implements OneOSAppDataWatch.FsOps {
        final Map<String, Integer> uids = new HashMap<>();
        final Map<String, Integer> modes = new HashMap<>();
        final Map<String, String> contexts = new HashMap<>();
        int chconCalls = 0;

        static String norm(File f) {
            return f.getAbsolutePath().replace('\\', '/');
        }

        void setTreeUid(File dir, int uid) {
            uids.put(norm(dir), uid);
            File[] children = dir.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!Files.isSymbolicLink(c.toPath())) {
                        setTreeUid(c, uid);
                    }
                }
            }
        }

        void setTreeContext(File dir, String ctx) {
            contexts.put(norm(dir), ctx);
            File[] children = dir.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!Files.isSymbolicLink(c.toPath())) {
                        setTreeContext(c, ctx);
                    }
                }
            }
        }

        @Override
        public int statUid(File file) {
            Integer v = uids.get(norm(file));
            return v != null ? v : -1;
        }

        @Override
        public String getSeContext(File file) {
            return contexts.get(norm(file));
        }

        @Override
        public void chownRecursive(File target, int uid, int gid) {
            setTreeUid(target, uid);
        }

        @Override
        public void chmod(File target, int mode) {
            modes.put(norm(target), mode);
        }

        @Override
        public void chconRecursive(File target, String context) {
            chconCalls++;
            setTreeContext(target, context);
        }
    }

    static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    static void writeFile(File f, String content) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    static String buildPackagesText(int count, String extraLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("android 1000 0 /data/system platform:targetSdkVersion=35\n");
        for (int i = 0; i < count; i++) {
            int uid = 15000 + i;
            sb.append("com.dummy.pkg").append(i)
                    .append(' ').append(uid)
                    .append(" 0 /data/user/0/com.dummy.pkg").append(i)
                    .append(" default:targetSdkVersion=35 123\n");
        }
        if (extraLines != null) {
            sb.append(extraLines);
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        // 1. Package name and orphan safety predicates
        check(OneOSAppDataWatch.isSafePackageName("io.github.a13e300.ksuwebui"), "ksuwebui pkg valid");
        check(OneOSAppDataWatch.isSafePackageName("com.a.b_1"), "underscores valid");
        check(!OneOSAppDataWatch.isSafePackageName(null), "null invalid");
        check(!OneOSAppDataWatch.isSafePackageName(""), "empty invalid");
        check(!OneOSAppDataWatch.isSafePackageName("."), "dot invalid");
        check(!OneOSAppDataWatch.isSafePackageName(".."), "dotdot invalid");
        check(!OneOSAppDataWatch.isSafePackageName("a..b"), "double dot invalid");
        check(!OneOSAppDataWatch.isSafePackageName(".a.b"), "leading dot invalid");
        check(!OneOSAppDataWatch.isSafePackageName("a.b."), "trailing dot invalid");
        check(!OneOSAppDataWatch.isSafePackageName("android"), "single label invalid");
        check(!OneOSAppDataWatch.isSafePackageName("com/foo"), "slash invalid");
        check(!OneOSAppDataWatch.isSafePackageName("com foo"), "space invalid");
        check(!OneOSAppDataWatch.isSafePackageName("1bad.pkg"), "leading digit invalid");
        StringBuilder longPkg = new StringBuilder("com.");
        for (int i = 0; i < 260; i++) longPkg.append('a');
        check(!OneOSAppDataWatch.isSafePackageName(longPkg.toString()), "over 255 chars invalid");

        check(!OneOSAppDataWatch.isSafeForOrphanRemoval("io.github.a13e300.ksuwebui", 1000), "uid 1000 blocked");
        check(!OneOSAppDataWatch.isSafeForOrphanRemoval("io.github.a13e300.ksuwebui", 14999), "uid <15000 blocked");
        check(!OneOSAppDataWatch.isSafeForOrphanRemoval("com.fahadali.oneos", 15999), "oneos protected");
        check(!OneOSAppDataWatch.isSafeForOrphanRemoval("com.android.providers.media", 15001), "media protected");
        check(OneOSAppDataWatch.isSafeForOrphanRemoval("io.github.a13e300.ksuwebui", 15280), "user app uid>=15000 allowed");

        // 2. parsePackagesList and expectedSeContext (matching guest_prepare.sh app_data_labels)
        String samplePl = buildPackagesText(22,
                "io.github.a13e300.ksuwebui 15410 0 /data/user/0/io.github.a13e300.ksuwebui default:targetSdkVersion=35 123\n"
                        + "com.legacy.app 15411 0 /data/user/0/com.legacy.app default:targetSdkVersion=27 123\n"
                        + "com.priv.app 15412 0 /data/user/0/com.priv.app default:privapp:targetSdkVersion=34 123\n"
                        + "bad line\n"
                        + "com.bad.uid -5 0 /data default:targetSdkVersion=34\n");
        Map<String, OneOSAppDataWatch.PackageEntry> parsed = OneOSAppDataWatch.parsePackagesList(samplePl);
        checkEq(15410, parsed.get("io.github.a13e300.ksuwebui").uid, "ksuwebui uid");
        checkEq("default:targetSdkVersion=35", parsed.get("io.github.a13e300.ksuwebui").seinfo, "ksuwebui seinfo");
        check(parsed.get("com.bad.uid") == null, "negative uid skipped");
        checkEq("u:object_r:app_data_file:s0:c34,c277,c512,c768",
                OneOSAppDataWatch.expectedSeContext(parsed.get("io.github.a13e300.ksuwebui")),
                "uid 15410 sdk 35 MCS categories");
        checkEq("u:object_r:app_data_file:s0:c512,c768",
                OneOSAppDataWatch.expectedSeContext(parsed.get("com.legacy.app")),
                "sdk <28 shared category");
        checkEq("u:object_r:app_data_file:s0:c512,c768",
                OneOSAppDataWatch.expectedSeContext(parsed.get("com.priv.app")),
                "privapp seinfo category");
        checkEq(null, OneOSAppDataWatch.expectedSeContext(new OneOSAppDataWatch.PackageEntry("android", 1000, "platform:targetSdkVersion=35")),
                "system uid <10000 returns null");

        // 3. EventLog 30120 / 39000 parser & deduplication
        Set<String> tags = new HashSet<>(Arrays.asList("am_clear_app_data_caller", "30120", "39000"));
        OneOSAppDataWatch.ClearRequest r30120 = OneOSAppDataWatch.parseEventLogLine(
                "I/am_clear_app_data_caller( 1320): [4200,15410,io.github.a13e300.ksuwebui]", 1320, tags);
        check(r30120 != null, "30120 parsed");
        checkEq(OneOSAppDataWatch.ClearKind.FULL, r30120.kind, "30120 kind FULL");
        checkEq(7, r30120.flags, "30120 flags default 7");

        check(OneOSAppDataWatch.parseEventLogLine(
                "I/am_clear_app_data_caller( 9999): [4200,15410,io.github.a13e300.ksuwebui]", 1320, tags) == null,
                "wrong pid ignored");
        OneOSAppDataWatch.ClearRequest rCache = OneOSAppDataWatch.parseEventLogLine(
                "I/39000( 1320): [4200,15410,io.github.a13e300.ksuwebui,23]", 1320, tags);
        check(rCache != null && rCache.kind == OneOSAppDataWatch.ClearKind.CACHE, "39000 flags=23 -> CACHE");
        OneOSAppDataWatch.ClearRequest rCachePadded = OneOSAppDataWatch.parseEventLogLine(
                "I/[39000] ( 1320): [4200,15410,io.github.a13e300.ksuwebui,23]", 1320, tags);
        check(rCachePadded != null && rCachePadded.kind == OneOSAppDataWatch.ClearKind.CACHE, "[39000] space-padded -> CACHE");
        OneOSAppDataWatch.ClearRequest rFullPadded = OneOSAppDataWatch.parseEventLogLine(
                "I/39000   ( 1320): [4200,15410,io.github.a13e300.ksuwebui,7]", 1320, tags);
        check(rFullPadded != null && rFullPadded.kind == OneOSAppDataWatch.ClearKind.FULL, "39000 space-padded -> FULL");
        OneOSAppDataWatch.ClearRequest rCodeCache = OneOSAppDataWatch.parseEventLogLine(
                "I/39000( 1320): [4200,15410,io.github.a13e300.ksuwebui,39]", 1320, tags);
        check(rCodeCache != null && rCodeCache.kind == OneOSAppDataWatch.ClearKind.CODE_CACHE, "39000 flags=39 -> CODE_CACHE");
        check(OneOSAppDataWatch.parseEventLogLine(
                "I/39000( 1320): [4200,15410,io.github.a13e300.ksuwebui,134217735]", 1320, tags) == null,
                "0x08000000 skip mask ignored");
        check(OneOSAppDataWatch.parseEventLogLine(
                "I/39000( 1320): [4200,1000,android,7]", 1320, tags) == null,
                "android package ignored");

        Map<String, Long> recent = new HashMap<>();
        check(!OneOSAppDataWatch.shouldDeduplicate(recent, r30120, 1000L), "first event not deduped");
        check(OneOSAppDataWatch.shouldDeduplicate(recent, r30120, 1500L), "repeat FULL within 750ms deduped");
        check(!OneOSAppDataWatch.shouldDeduplicate(recent, rCache, 1500L), "different kind CACHE not deduped");
        check(!OneOSAppDataWatch.shouldDeduplicate(recent, r30120, 1800L), "after 750ms window not deduped");

        // 4. Clear Data / Cache / CodeCache & symlink guard & privapp SELinux guard
        Path rootPath = Files.createTempDirectory("oneos_appdata_test");
        File tmpRoot = rootPath.toFile();
        File packagesFile = new File(tmpRoot, "data/system/packages.list");
        File userCe = new File(tmpRoot, "data/user/0");
        File userDe = new File(tmpRoot, "data/user_de/0");
        File extRoot = new File(tmpRoot, "data/media/0/Android");
        File profRoot = new File(tmpRoot, "data/misc/profiles");
        File appRoot = new File(tmpRoot, "data/app");
        userCe.mkdirs(); userDe.mkdirs(); extRoot.mkdirs(); profRoot.mkdirs(); appRoot.mkdirs();

        String ksu = "io.github.a13e300.ksuwebui";
        String privPkg = "com.example.privsample";
        writeFile(packagesFile, buildPackagesText(22,
                ksu + " 15410 0 /data/user/0/" + ksu + " default:targetSdkVersion=35 123\n"
                        + privPkg + " 15415 0 /data/user/0/" + privPkg + " default:privapp:targetSdkVersion=35 123\n"));
        OneOSAppDataWatch.RootPaths roots = new OneOSAppDataWatch.RootPaths(
                packagesFile, userCe, userDe, extRoot, profRoot, appRoot);
        MockFsOps ops = new MockFsOps();

        // Populate ksuwebui data
        File ceKsu = new File(userCe, ksu);
        File deKsu = new File(userDe, ksu);
        File extKsu = new File(extRoot, "data/" + ksu);
        File profCurKsu = new File(profRoot, "cur/0/" + ksu);
        writeFile(new File(ceKsu, "shared_prefs/prefs.xml"), "pref=1");
        writeFile(new File(ceKsu, "lib/libnative.so"), "elf");
        writeFile(new File(ceKsu, "cache/c1.bin"), "c1");
        writeFile(new File(ceKsu, "code_cache/cc1.dex"), "cc1");
        writeFile(new File(deKsu, "cache/main.jar"), "jar");
        writeFile(new File(deKsu, "code_cache/cc2.dex"), "cc2");
        writeFile(new File(extKsu, "cache/ec.bin"), "ec");
        writeFile(new File(extKsu, "files/keep.dat"), "keep");
        writeFile(new File(profCurKsu, "primary.prof"), "prof");
        ops.setTreeUid(ceKsu, 15410);
        ops.setTreeUid(deKsu, 15410);
        ops.setTreeUid(extKsu, 15410);
        ops.setTreeUid(profCurKsu, 15410);

        // Symlink trap outside app directory
        File outsideDir = new File(tmpRoot, "outside_secret");
        File secretFile = new File(outsideDir, "do_not_delete.txt");
        writeFile(secretFile, "secret");
        boolean symlinkTested = false;
        try {
            Files.createSymbolicLink(new File(deKsu, "cache/escape_link").toPath(), outsideDir.toPath());
            symlinkTested = true;
        } catch (IOException | SecurityException | UnsupportedOperationException ignored) {
            // Non-admin Windows without Developer Mode may forbid symlink creation; WSL Linux always tests this.
        }

        // 4a. CODE_CACHE clear preserves cache/main.jar & prefs
        OneOSAppDataWatch.handleClearRequest(new OneOSAppDataWatch.ClearRequest(ksu, 39, OneOSAppDataWatch.ClearKind.CODE_CACHE), roots, ops);
        check(!new File(ceKsu, "code_cache/cc1.dex").exists(), "CE code_cache file cleared");
        check(!new File(deKsu, "code_cache/cc2.dex").exists(), "DE code_cache file cleared");
        check(new File(deKsu, "cache/main.jar").exists(), "DE cache/main.jar preserved by CODE_CACHE");
        check(new File(ceKsu, "shared_prefs/prefs.xml").exists(), "prefs preserved by CODE_CACHE");

        // 4b. CACHE clear wipes cache & code_cache & ext/cache, leaves shared_prefs & lib & ext/files & prof, follows no symlink
        OneOSAppDataWatch.handleClearRequest(new OneOSAppDataWatch.ClearRequest(ksu, 23, OneOSAppDataWatch.ClearKind.CACHE), roots, ops);
        check(!new File(ceKsu, "cache/c1.bin").exists(), "CE cache cleared");
        check(!new File(deKsu, "cache/main.jar").exists(), "DE cache/main.jar cleared");
        check(!new File(extKsu, "cache/ec.bin").exists(), "Ext cache cleared");
        if (symlinkTested) {
            check(!Files.isSymbolicLink(new File(deKsu, "cache/escape_link").toPath()), "escape symlink unlinked");
            check(secretFile.exists(), "symlink target NEVER deleted");
        }
        check(new File(ceKsu, "shared_prefs/prefs.xml").exists(), "prefs preserved by CACHE clear");
        check(new File(ceKsu, "lib/libnative.so").exists(), "lib preserved by CACHE clear");
        check(new File(extKsu, "files/keep.dat").exists(), "ext files preserved by CACHE clear");
        check(new File(profCurKsu, "primary.prof").exists(), "profile preserved by CACHE clear");

        // 4c. FULL clear wipes everything except CE lib/ and recreates structure with right uid + MCS label
        writeFile(new File(ceKsu, "cache/c2.bin"), "c2");
        writeFile(new File(deKsu, "files/state.db"), "db");
        OneOSAppDataWatch.handleClearRequest(new OneOSAppDataWatch.ClearRequest(ksu, 7, OneOSAppDataWatch.ClearKind.FULL), roots, ops);
        check(!new File(ceKsu, "shared_prefs/prefs.xml").exists(), "FULL wiped prefs");
        check(!new File(deKsu, "files/state.db").exists(), "FULL wiped DE files");
        check(!new File(extKsu, "files/keep.dat").exists(), "FULL wiped ext files");
        check(!new File(profCurKsu, "primary.prof").exists(), "FULL wiped profile");
        check(new File(ceKsu, "lib/libnative.so").exists(), "FULL preserved CE lib/");
        check(new File(ceKsu, "cache").isDirectory() && new File(deKsu, "cache").isDirectory(), "FULL recreated cache dirs");
        checkEq("u:object_r:app_data_file:s0:c34,c277,c512,c768", ops.getSeContext(ceKsu), "FULL set CE MCS context");
        checkEq("u:object_r:app_data_file:s0:c34,c277,c512,c768", ops.getSeContext(deKsu), "FULL set DE MCS context");

        // 4d. Privapp label preservation on clear
        File cePriv = new File(userCe, privPkg);
        File dePriv = new File(userDe, privPkg);
        writeFile(new File(cePriv, "files/a.txt"), "x");
        writeFile(new File(dePriv, "files/b.txt"), "y");
        ops.setTreeUid(cePriv, 15415);
        ops.setTreeUid(dePriv, 15415);
        ops.setTreeContext(cePriv, "u:object_r:privapp_data_file:s0:c512,c768");
        ops.setTreeContext(dePriv, "u:object_r:privapp_data_file:s0:c512,c768");
        OneOSAppDataWatch.handleClearRequest(new OneOSAppDataWatch.ClearRequest(privPkg, 7, OneOSAppDataWatch.ClearKind.FULL), roots, ops);
        checkEq("u:object_r:privapp_data_file:s0:c512,c768", ops.getSeContext(cePriv), "privapp_data_file preserved on CE");
        checkEq("u:object_r:privapp_data_file:s0:c512,c768", ops.getSeContext(dePriv), "privapp_data_file preserved on DE");

        // 5. handlePackagesDiff: guard (<20 pkgs), uninstall cleanup + orphaned APK dirs, reinstall wipe + nested UID fix
        Map<String, OneOSAppDataWatch.PackageEntry> prevMap = new LinkedHashMap<>(
                OneOSAppDataWatch.parsePackagesList(buildPackagesText(22,
                        ksu + " 15280 0 /data/user/0/" + ksu + " default:targetSdkVersion=35 123\n"
                                + "com.sys.kept 10400 0 /data/user/0/com.sys.kept default:targetSdkVersion=35 123\n")));
        Map<String, OneOSAppDataWatch.PackageEntry> tinyMap = OneOSAppDataWatch.parsePackagesList(buildPackagesText(3, null));
        writeFile(new File(userCe, ksu + "/guard.txt"), "must_stay");
        OneOSAppDataWatch.handlePackagesDiff(prevMap, tinyMap, roots, ops);
        check(new File(userCe, ksu + "/guard.txt").exists(), "MIN_VALID_PACKAGES < 20 guard skipped deletion");

        // Now uninstall both ksuwebui (uid=15280) and com.sys.kept (uid=10400)
        File apk1 = new File(appRoot, "~~rand1/" + ksu + "-hash1/base.apk");
        File apk2 = new File(appRoot, "~~rand2/" + ksu + "-hash2/base.apk");
        File apkLegacy = new File(appRoot, ksu + "-1/base.apk");
        File nonApk = new File(appRoot, "~~rand3/" + ksu + "-hash3/not_an_apk.txt");
        writeFile(apk1, "apk1");
        writeFile(apk2, "apk2");
        writeFile(apkLegacy, "apk3");
        writeFile(nonApk, "keep");
        writeFile(new File(extRoot, "media/" + ksu + "/m.jpg"), "m");
        writeFile(new File(extRoot, "obb/" + ksu + "/main.obb"), "obb");
        writeFile(new File(profRoot, "ref/0/" + ksu + "/primary.prof"), "ref");
        writeFile(new File(userCe, "com.sys.kept/keep.txt"), "sys");

        Map<String, OneOSAppDataWatch.PackageEntry> afterUninstall = new LinkedHashMap<>(
                OneOSAppDataWatch.parsePackagesList(buildPackagesText(22, null)));
        OneOSAppDataWatch.handlePackagesDiff(prevMap, afterUninstall, roots, ops);
        check(!new File(userCe, ksu).exists(), "uninstall deleted CE");
        check(!new File(userDe, ksu).exists(), "uninstall deleted DE");
        check(!new File(extRoot, "data/" + ksu).exists(), "uninstall deleted Android/data");
        check(!new File(extRoot, "media/" + ksu).exists(), "uninstall deleted Android/media");
        check(!new File(extRoot, "obb/" + ksu).exists(), "uninstall deleted Android/obb");
        check(!new File(profRoot, "cur/0/" + ksu).exists(), "uninstall deleted profile cur");
        check(!new File(profRoot, "ref/0/" + ksu).exists(), "uninstall deleted profile ref");
        check(!apk1.getParentFile().exists(), "uninstall deleted ~~rand1 APK dir");
        check(!new File(appRoot, "~~rand1").exists(), "empty ~~rand1 parent cleaned");
        check(!apk2.getParentFile().exists(), "uninstall deleted duplicate ~~rand2 APK dir");
        check(!apkLegacy.getParentFile().exists(), "uninstall deleted legacy APK dir");
        check(nonApk.exists(), "dir without .apk untouched by removeOrphanedAppCodeDirs");
        check(new File(userCe, "com.sys.kept/keep.txt").exists(), "uid <15000 never deleted by orphan cleanup");

        // Reinstall over stale leftover data (newlyAdded with stale uid 15280 on disk -> wiped & recreated as 15410 + MCS)
        writeFile(new File(userCe, ksu + "/stale.txt"), "old_crash_trigger");
        writeFile(new File(userDe, ksu + "/cache/main.jar"), "stale_readonly_jar");
        writeFile(new File(extRoot, "data/" + ksu + "/old.dat"), "old_ext");
        writeFile(new File(profRoot, "cur/0/" + ksu + "/primary.prof"), "old_prof");
        ops.setTreeUid(new File(userCe, ksu), 15280);
        ops.setTreeUid(new File(userDe, ksu), 15280);
        ops.setTreeUid(new File(extRoot, "data/" + ksu), 15280);
        ops.setTreeUid(new File(profRoot, "cur/0/" + ksu), 15280);
        ops.setTreeContext(new File(userDe, ksu), "u:object_r:app_data_file:s0:c29,c277,c512,c768");

        Map<String, OneOSAppDataWatch.PackageEntry> afterReinstall = new LinkedHashMap<>(
                OneOSAppDataWatch.parsePackagesList(buildPackagesText(22,
                        ksu + " 15410 0 /data/user/0/" + ksu + " default:targetSdkVersion=35 123\n")));
        OneOSAppDataWatch.handlePackagesDiff(afterUninstall, afterReinstall, roots, ops);
        check(!new File(userCe, ksu + "/stale.txt").exists(), "reinstall wiped stale CE data");
        check(!new File(userDe, ksu + "/cache/main.jar").exists(), "reinstall wiped stale DE main.jar");
        check(!new File(extRoot, "data/" + ksu + "/old.dat").exists(), "reinstall wiped stale ext data");
        check(!new File(profRoot, "cur/0/" + ksu + "/primary.prof").exists(), "reinstall wiped stale profile");
        checkEq(15410, ops.statUid(new File(userCe, ksu)), "reinstall CE uid 15410");
        checkEq(15410, ops.statUid(new File(userDe, ksu)), "reinstall DE uid 15410");
        checkEq("u:object_r:app_data_file:s0:c34,c277,c512,c768", ops.getSeContext(new File(userDe, ksu)),
                "reinstall DE MCS context updated to c34,c277,c512,c768");

        // Nested child UID mismatch (top-level 15410, nested cache/main.jar 15280)
        File nestedJar = new File(userDe, ksu + "/cache/main.jar");
        writeFile(nestedJar, "nested");
        ops.uids.put(MockFsOps.norm(nestedJar), 15280);
        check(OneOSAppDataWatch.hasChildUidMismatch(new File(userDe, ksu), 15410, ops), "nested cache/main.jar mismatch detected");
        OneOSAppDataWatch.ensurePackageStorage(afterReinstall.get(ksu), false, roots, ops);
        checkEq(15410, ops.statUid(nestedJar), "nested cache/main.jar realigned to 15410");

        OneOSAppDataWatch.safeDeleteTree(tmpRoot);
        System.out.println("TestOneOSAppDataWatch: ALL PASSED (symlinkTested=" + symlinkTested + ")");
    }
}
"""


class AppDataLifecycleTests(unittest.TestCase):
    def test_edm_stub_dex_and_switch_flag(self):
        dex_bytes = EDM_DEX.read_bytes()
        for sym in (b'LOneOSAppDataWatch;', b'LOneOSEdmStub;', b'--app-data'):
            self.assertIn(sym, dex_bytes, f'missing {sym!r} in OneOSEdmStub.dex')

        switch_txt = ONEOS_SWITCH.read_text(encoding='utf-8')
        self.assertIn('ONEOS_GUEST_APP_DATA_WATCH', switch_txt)
        self.assertIn('--app-data', switch_txt)

    def test_java_app_data_watch_unit(self):
        android_jar = find_android_jar()
        tools = find_java_tools()
        if not android_jar or not tools:
            self.skipTest(f'missing android.jar ({android_jar}) or JDK ({tools})')
        javac, java = tools

        with tempfile.TemporaryDirectory() as td:
            td_path = Path(td)
            classes_dir = td_path / 'classes'
            classes_dir.mkdir()
            harness_src = td_path / 'TestOneOSAppDataWatch.java'
            harness_src.write_text(JAVA_TEST_HARNESS, encoding='utf-8', newline='\n')

            jc_cmd = [
                javac,
                '--release', '17',
                '-cp', to_tool_path(android_jar, javac),
                '-d', to_tool_path(classes_dir, javac),
                to_tool_path(APP_DATA_JAVA, javac),
                to_tool_path(harness_src, javac),
            ]
            res = subprocess.run(jc_cmd, capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f'javac failed:\n{res.stdout}\n{res.stderr}')

            sep = ';' if (os.name == 'nt' or java.lower().endswith('.exe')) else ':'
            cp = f'{to_tool_path(classes_dir, java)}{sep}{to_tool_path(android_jar, java)}'
            run_res = subprocess.run([java, '-cp', cp, 'TestOneOSAppDataWatch'], capture_output=True, text=True)
            self.assertEqual(run_res.returncode, 0, f'java harness failed:\n{run_res.stdout}\n{run_res.stderr}')
            self.assertIn('ALL PASSED', run_res.stdout)

    def test_shell_preboot_realign_and_orphan_cleanup(self):
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')
        gp_txt = GUEST_PREPARE.read_text(encoding='utf-8')
        realign_block = slice_block(
            gp_txt,
            'realigned=0\nif [ -s "$STAGE/data/system/packages.list" ]; then\n',
            'echo "App data dirs realigned to their package uids: $realigned"\n',
        ) + 'echo "App data dirs realigned to their package uids: $realigned"\n'

        orphan_block = slice_block(
            gp_txt,
            '# Prune leftover internal/external data directories of uninstalled user apps\n',
            '\necho "=== 5.11 ',
        )

        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            shims = r / 'shims'
            shims.mkdir()
            uid_map = r / 'uid_map'
            ctx_map = r / 'ctx_map'
            chown_log = r / 'chown.log'
            real_stat = shutil.which('stat')
            real_chown = shutil.which('chown')

            # Mock stat reads per-path uid/selinux overrides, falling back to real stat.
            stat_shim = shims / 'stat'
            stat_shim.write_text(f"""#!/bin/sh
fmt="$2"
path="$3"
if [ "$1" = "-c" ] && [ "$fmt" = "%u" ]; then
    v=$(awk -v p="$path" '$1 == p {{ print $2; exit }}' "{uid_map}" 2>/dev/null)
    if [ -n "$v" ]; then echo "$v"; exit 0; fi
elif [ "$1" = "-c" ] && [ "$fmt" = "%C" ]; then
    v=$(awk -v p="$path" '$1 == p {{ print $2; exit }}' "{ctx_map}" 2>/dev/null)
    if [ -n "$v" ]; then echo "$v"; exit 0; fi
elif [ "$1" = "-c" ] && [ "$fmt" = "%u %n" ]; then
    shift 2
    for p in "$@"; do
        v=$(awk -v p="$p" '$1 == p {{ print $2; exit }}' "{uid_map}" 2>/dev/null)
        [ -n "$v" ] || v=$("{real_stat}" -c %u "$p")
        echo "$v $p"
    done
    exit 0
fi
exec "{real_stat}" "$@"
""", encoding='utf-8', newline='\n')
            stat_shim.chmod(0o755)

            chown_shim = shims / 'chown'
            chown_shim.write_text(f"""#!/bin/sh
echo "$*" >> "{chown_log}"
exit 0
""", encoding='utf-8', newline='\n')
            chown_shim.chmod(0o755)

            def write_pl(stage: Path, count: int, extra: str = ''):
                pl = stage / 'data/system/packages.list'
                pl.parent.mkdir(parents=True, exist_ok=True)
                lines = ['android 1000 0 /data/system platform:targetSdkVersion=35\n']
                for i in range(count):
                    lines.append(f'com.dummy.p{i} {15000 + i} 0 /data/user/0/com.dummy.p{i} default:targetSdkVersion=35 1\n')
                if extra:
                    lines.append(extra)
                pl.write_text(''.join(lines), encoding='utf-8', newline='\n')

            # A. Realign: top-level mismatch + nested user-app mismatch + skip nested <15000
            stage = r / 'stage_a'
            (stage / 'data/user/0/com.user.top').mkdir(parents=True)
            (stage / 'data/user_de/0/com.user.nested/cache').mkdir(parents=True)
            (stage / 'data/user_de/0/com.user.nested/cache/main.jar').write_text('jar')
            (stage / 'data/user/0/com.sys.nested/cache').mkdir(parents=True)
            write_pl(
                stage,
                21,
                'com.user.top 15410 0 /data/user/0/com.user.top default:targetSdkVersion=35 1\n'
                'com.user.nested 15411 0 /data/user/0/com.user.nested default:targetSdkVersion=35 1\n'
                'com.sys.nested 10400 0 /data/user/0/com.sys.nested default:targetSdkVersion=35 1\n',
            )
            uid_map.write_text(
                f'{stage}/data/user/0/com.user.top 15280\n'
                f'{stage}/data/user_de/0/com.user.nested 15411\n'
                f'{stage}/data/user_de/0/com.user.nested/cache 15411\n'
                f'{stage}/data/user_de/0/com.user.nested/cache/main.jar 15280\n'
                f'{stage}/data/user/0/com.sys.nested 10400\n'
                f'{stage}/data/user/0/com.sys.nested/cache 0\n',
                encoding='utf-8',
                newline='\n',
            )
            ctx_map.write_text('', encoding='utf-8')
            chown_log.write_text('', encoding='utf-8')

            env = os.environ.copy()
            env['PATH'] = f'{shims}:{env["PATH"]}'
            script_a = f'STAGE="{stage}"\n{realign_block}'
            res_a = subprocess.run(['sh', '-ec', script_a], env=env, check=True, capture_output=True, text=True)
            self.assertIn('App data dirs realigned to their package uids: 2', res_a.stdout)
            calls = chown_log.read_text()
            self.assertIn(f'-h -R 15410:15410 {stage}/data/user/0/com.user.top', calls)
            self.assertIn(f'-h -R 15411:15411 {stage}/data/user_de/0/com.user.nested', calls)
            self.assertNotIn('com.sys.nested', calls)

            # B. Orphan cleanup guards (<20 packages, packages-backup.xml) & selective pruning
            stage_b = r / 'stage_b'
            for p in (
                'data/user/0/io.github.a13e300.ksuwebui',
                'data/user_de/0/io.github.a13e300.ksuwebui',
                'data/media/0/Android/data/io.github.a13e300.ksuwebui',
                'data/media/0/Android/media/io.github.a13e300.ksuwebui',
                'data/media/0/Android/obb/io.github.a13e300.ksuwebui',
                'data/misc/profiles/cur/0/io.github.a13e300.ksuwebui',
                'data/user/0/com.dummy.p0',
                'data/user/0/com.sys.orphan',
                'data/user/0/com.fahadali.oneos.addon',
                'data/user/0/com.priv.orphan',
                'data/user/0/weird_nodot',
            ):
                (stage_b / p).mkdir(parents=True, exist_ok=True)
            outside = r / 'outside_b'
            outside.mkdir()
            (outside / 'keep.txt').write_text('keep')
            os.symlink(outside, stage_b / 'data/user/0/com.sym.orphan')

            uid_map.write_text(
                f'{stage_b}/data/user/0/io.github.a13e300.ksuwebui 15280\n'
                f'{stage_b}/data/user_de/0/io.github.a13e300.ksuwebui 15280\n'
                f'{stage_b}/data/user/0/com.dummy.p0 15000\n'
                f'{stage_b}/data/user/0/com.sys.orphan 10200\n'
                f'{stage_b}/data/user/0/com.fahadali.oneos.addon 15888\n'
                f'{stage_b}/data/user/0/com.priv.orphan 15500\n'
                f'{stage_b}/data/user/0/weird_nodot 15900\n',
                encoding='utf-8',
                newline='\n',
            )
            ctx_map.write_text(
                f'{stage_b}/data/user/0/io.github.a13e300.ksuwebui u:object_r:app_data_file:s0:c29,c277\n'
                f'{stage_b}/data/user/0/com.priv.orphan u:object_r:privapp_data_file:s0\n',
                encoding='utf-8',
                newline='\n',
            )

            # Guard 1: <20 entries in packages.list -> keep everything
            write_pl(stage_b, 5)
            script_b = f'STAGE="{stage_b}"\n{orphan_block}'
            res_b1 = subprocess.run(['sh', '-ec', script_b], env=env, check=True, capture_output=True, text=True)
            self.assertTrue((stage_b / 'data/user/0/io.github.a13e300.ksuwebui').exists())
            self.assertEqual('', res_b1.stdout.strip())

            # Guard 2: packages-backup.xml present -> keep everything
            write_pl(stage_b, 22)
            backup_xml = stage_b / 'data/system/packages-backup.xml'
            backup_xml.write_text('<packages/>')
            subprocess.run(['sh', '-ec', script_b], env=env, check=True, capture_output=True, text=True)
            self.assertTrue((stage_b / 'data/user/0/io.github.a13e300.ksuwebui').exists())
            backup_xml.unlink()

            # Real prune
            res_b3 = subprocess.run(['sh', '-ec', script_b], env=env, check=True, capture_output=True, text=True)
            self.assertIn("Uninstalled apps' data folders removed: 6", res_b3.stdout)
            self.assertFalse((stage_b / 'data/user/0/io.github.a13e300.ksuwebui').exists())
            self.assertFalse((stage_b / 'data/user_de/0/io.github.a13e300.ksuwebui').exists())
            self.assertFalse((stage_b / 'data/media/0/Android/data/io.github.a13e300.ksuwebui').exists())
            self.assertFalse((stage_b / 'data/media/0/Android/media/io.github.a13e300.ksuwebui').exists())
            self.assertFalse((stage_b / 'data/media/0/Android/obb/io.github.a13e300.ksuwebui').exists())
            self.assertFalse((stage_b / 'data/misc/profiles/cur/0/io.github.a13e300.ksuwebui').exists())
            self.assertTrue((stage_b / 'data/user/0/com.dummy.p0').exists())
            self.assertTrue((stage_b / 'data/user/0/com.sys.orphan').exists())
            self.assertTrue((stage_b / 'data/user/0/com.fahadali.oneos.addon').exists())
            self.assertTrue((stage_b / 'data/user/0/com.priv.orphan').exists())
            self.assertTrue((stage_b / 'data/user/0/weird_nodot').exists())
            self.assertTrue((outside / 'keep.txt').exists())

    def test_shell_fix_app_dirs_and_ensure_app_storage(self):
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')
        gp_txt = GUEST_PREPARE.read_text(encoding='utf-8')
        fix_txt = slice_block(
            gp_txt,
            'cat > "$STAGE/data/local/tmp/fix_app_dirs.sh" <<\'FIXAPPDIRS\'\n',
            '\nFIXAPPDIRS\n',
        )
        prof_loop = slice_block(
            fix_txt,
            '    for d in "/data/misc/profiles/cur/0/$pkg" "/data/misc/profiles/ref/0/$pkg"; do\n',
            '\n    done\n',
        ) + '\n    done\n'
        realign_block = slice_block(
            fix_txt,
            'realigned=0\nif [ -f /data/system/packages.list ]; then\n',
            'echo "[fix_app_dirs] realigned $realigned data dirs to their app uid"\n',
        ) + 'echo "[fix_app_dirs] realigned $realigned data dirs to their app uid"\n'
        code_files_block = slice_block(
            fix_txt,
            '# Code files in GMS Dynamite app_chimera',
            'echo "[fix_app_dirs] made $code_files code files read-only"\n',
        ) + 'echo "[fix_app_dirs] made $code_files code files read-only"\n'

        ensure_raw = slice_block(
            gp_txt,
            'cat > "$STAGE/data/local/tmp/ensure_app_storage.sh" <<\'ENSUREAPP\'\n',
            '\nENSUREAPP\n',
        )
        ensure_body = ensure_raw.split('\n', 1)[1]

        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            shims = r / 'shims'
            shims.mkdir()
            uid_map = r / 'uid_map'
            ctx_map = r / 'ctx_map'
            chown_log = r / 'chown.log'
            chcon_log = r / 'chcon.log'
            real_stat = shutil.which('stat')

            (shims / 'stat').write_text(f"""#!/bin/sh
fmt="$2"
path="$3"
if [ "$1" = "-c" ] && [ "$fmt" = "%u" ]; then
    v=$(awk -v p="$path" '$1 == p {{ print $2; exit }}' "{uid_map}" 2>/dev/null)
    if [ -n "$v" ]; then echo "$v"; exit 0; fi
elif [ "$1" = "-c" ] && [ "$fmt" = "%C" ]; then
    v=$(awk -v p="$path" '$1 == p {{ print $2; exit }}' "{ctx_map}" 2>/dev/null)
    if [ -n "$v" ]; then echo "$v"; exit 0; fi
fi
exec "{real_stat}" "$@"
""", encoding='utf-8', newline='\n')
            (shims / 'stat').chmod(0o755)
            (shims / 'chown').write_text(f'#!/bin/sh\necho "$*" >> "{chown_log}"\nexit 0\n', encoding='utf-8', newline='\n')
            (shims / 'chown').chmod(0o755)
            (shims / 'chcon').write_text(f'#!/bin/sh\necho "$*" >> "{chcon_log}"\nexit 0\n', encoding='utf-8', newline='\n')
            (shims / 'chcon').chmod(0o755)

            env = os.environ.copy()
            env['PATH'] = f'{shims}:{env["PATH"]}'

            # 1. fix_app_dirs.sh checks
            froot = r / 'fix_root'
            pl_f = froot / 'data/system/packages.list'
            pl_f.parent.mkdir(parents=True)
            pl_f.write_text(
                'io.github.a13e300.ksuwebui 15410 0 /data/user/0/io.github.a13e300.ksuwebui default:targetSdkVersion=35 1\n'
                'com.sys.nested 10400 0 /data/user/0/com.sys.nested default:targetSdkVersion=35 1\n',
                encoding='utf-8',
                newline='\n',
            )
            gms_jar = froot / 'data/user_de/0/com.google.android.gms/app_chimera/m/mod.jar'
            gms_jar.parent.mkdir(parents=True)
            gms_jar.write_text('gms')
            gms_jar.chmod(0o755)

            ksu_main_jar = froot / 'data/user_de/0/io.github.a13e300.ksuwebui/cache/main.jar'
            ksu_main_jar.parent.mkdir(parents=True)
            ksu_main_jar.write_text('libsu')
            ksu_main_jar.chmod(0o444)

            ksu_other_jar = froot / 'data/user/0/io.github.a13e300.ksuwebui/files/other.jar'
            ksu_other_jar.parent.mkdir(parents=True)
            ksu_other_jar.write_text('other')
            ksu_other_jar.chmod(0o755)

            sys_cache = froot / 'data/user/0/com.sys.nested/cache'
            sys_cache.mkdir(parents=True)

            prof_cur = froot / 'data/misc/profiles/cur/0/io.github.a13e300.ksuwebui'
            prof_cur.mkdir(parents=True)
            (prof_cur / 'primary.prof').write_text('prof')

            uid_map.write_text(
                f'{froot}/data/user/0/io.github.a13e300.ksuwebui 15410\n'
                f'{froot}/data/user/0/io.github.a13e300.ksuwebui/cache 15410\n'
                f'{froot}/data/user/0/io.github.a13e300.ksuwebui/files 15410\n'
                f'{froot}/data/user_de/0/io.github.a13e300.ksuwebui 15410\n'
                f'{froot}/data/user_de/0/io.github.a13e300.ksuwebui/cache 15410\n'
                f'{ksu_main_jar} 15280\n'
                f'{froot}/data/user/0/com.sys.nested 10400\n'
                f'{sys_cache} 0\n'
                f'{prof_cur} 15410\n'
                f'{prof_cur}/primary.prof 15280\n',
                encoding='utf-8',
                newline='\n',
            )
            ctx_map.write_text('', encoding='utf-8')
            chown_log.write_text('', encoding='utf-8')

            prof_script = (
                f'profile_dirs=0; pkg=io.github.a13e300.ksuwebui; uid=15410\n'
                + prof_loop.replace('/data/', f'{froot}/data/')
                + '\n'
                + realign_block.replace('/data/', f'{froot}/data/')
                + '\n'
                + code_files_block.replace('/data/', f'{froot}/data/')
            )
            res_fix = subprocess.run(['sh', '-ec', prof_script], env=env, check=True, capture_output=True, text=True)
            self.assertIn('[fix_app_dirs] realigned 1 data dirs to their app uid', res_fix.stdout)
            self.assertIn('[fix_app_dirs] made 1 code files read-only', res_fix.stdout)
            self.assertEqual(stat.S_IMODE(gms_jar.stat().st_mode) & 0o222, 0, 'GMS app_chimera jar must become read-only')
            self.assertNotEqual(stat.S_IMODE(ksu_main_jar.stat().st_mode) & 0o200, 0, 'cache/main.jar must heal to u+w')
            self.assertNotEqual(stat.S_IMODE(ksu_other_jar.stat().st_mode) & 0o200, 0, 'non-GMS jars must keep u+w')
            chown_out = chown_log.read_text()
            self.assertIn(f'-h -R 15410:15410 {prof_cur}', chown_out)
            self.assertIn(f'-h -R 15410:15410 {froot}/data/user_de/0/io.github.a13e300.ksuwebui', chown_out)
            self.assertNotIn('com.sys.nested', chown_out)

            # 2. ensure_app_storage.sh checks
            eroot = r / 'ensure_root'
            pl_e = eroot / 'data/system/packages.list'
            pl_e.parent.mkdir(parents=True)
            pl_e.write_text(
                'io.github.a13e300.ksuwebui 15410 0 /data/user/0/io.github.a13e300.ksuwebui default:targetSdkVersion=35 1\n'
                'com.example.priv 15415 0 /data/user/0/com.example.priv default:privapp:targetSdkVersion=35 1\n'
                'com.brand.new 15420 0 /data/user/0/com.brand.new default:targetSdkVersion=34 1\n',
                encoding='utf-8',
                newline='\n',
            )
            ksu_de_e = eroot / 'data/user_de/0/io.github.a13e300.ksuwebui'
            (ksu_de_e / 'cache').mkdir(parents=True)
            (ksu_de_e / 'cache/main.jar').write_text('jar')
            priv_ce_e = eroot / 'data/user/0/com.example.priv'
            priv_ce_e.mkdir(parents=True)
            prof_e = eroot / 'data/misc/profiles/cur/0/io.github.a13e300.ksuwebui'
            prof_e.mkdir(parents=True)

            uid_map.write_text(
                f'{ksu_de_e} 15410\n'
                f'{ksu_de_e}/cache 15410\n'
                f'{ksu_de_e}/cache/main.jar 15280\n'
                f'{priv_ce_e} 15415\n'
                f'{prof_e} 15280\n',
                encoding='utf-8',
                newline='\n',
            )
            ctx_map.write_text(
                f'{ksu_de_e} u:object_r:app_data_file:s0:c29,c277,c512,c768\n'
                f'{priv_ce_e} u:object_r:privapp_data_file:s0:c512,c768\n',
                encoding='utf-8',
                newline='\n',
            )
            chown_log.write_text('', encoding='utf-8')
            chcon_log.write_text('', encoding='utf-8')

            ensure_script = ensure_body.replace('/data/', f'{eroot}/data/')
            res_e = subprocess.run(['sh', '-ec', ensure_script], env=env, check=True, capture_output=True, text=True)
            chown_e = chown_log.read_text()
            chcon_e = chcon_log.read_text()
            self.assertIn(f'-h -R 15410:15410 {ksu_de_e}', chown_e)
            self.assertIn(f'-h -R 15410:15410 {prof_e}', chown_e)
            self.assertIn(f'-h -R u:object_r:app_data_file:s0:c34,c277,c512,c768 {ksu_de_e}', chcon_e)
            self.assertNotIn(str(priv_ce_e), chcon_e, 'privapp_data_file must not be overwritten')
            self.assertTrue((eroot / 'data/user/0/com.brand.new').is_dir())
            self.assertTrue((eroot / 'data/misc/profiles/cur/0/com.brand.new').is_dir())
            self.assertTrue((eroot / 'data/misc/profiles/ref/0/com.brand.new').is_dir())
            self.assertIn('ensure_app_storage', res_e.stdout)


if __name__ == '__main__':
    unittest.main(verbosity=2)
