import android.os.FileObserver;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.EventLog;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps guest app data, cache, profiles, and orphaned APK code folders synchronized
 * with PackageManager changes inside the guest mount namespace.
 *
 * Why needed:
 * OneOS guards share the host installd and drop IInstalld.clearAppData /
 * clearAppDataWithPreservedCacheEntries / destroyAppData / rmPackageDir so the guest
 * cannot modify One UI's /data. Inside the guest, this leaves Settings -> Clear Data /
 * Clear Cache as no-ops and leaves orphaned CE/DE/external/profile/APK directories on
 * uninstall or reinstall (whose stale UIDs, read-only cache jars, and SELinux MCS
 * categories break reinstalled apps).
 *
 * Runs as root inside OneOSEdmStub --multi (guest mount namespace only).
 */
public final class OneOSAppDataWatch {
    public static final int FLAG_STORAGE_CE = 1 << 0;
    public static final int FLAG_STORAGE_DE = 1 << 1;
    public static final int FLAG_STORAGE_EXTERNAL = 1 << 2;
    public static final int FLAG_CLEAR_CACHE_ONLY = 1 << 4;
    public static final int FLAG_CLEAR_CODE_CACHE_ONLY = 1 << 5;
    public static final int FLAG_SKIP_CLEAR_MASK = 0x08000000;

    static final int TAG_AM_CLEAR_APP_DATA_CALLER = 30120;
    static final int TAG_OPLUS_CLEAR_APP_DATA = 39000;
    static final int EXT_DATA_GID = 1078; // ext_data_rw
    static final int GUEST_APP_UID_MIN = 15000;
    static final int GUEST_APP_UID_MAX = 19999;
    static final int ANDROID_APP_UID_MIN = 10000;
    static final int MIN_VALID_PACKAGES = 20;
    static final long DEDUP_WINDOW_MS = 750L;

    private static final Pattern SAFE_PKG =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");
    private static final Pattern SEINFO_SDK =
            Pattern.compile("^(default|platform)(:privapp)?:targetSdkVersion=([0-9]+)(?:$|[^0-9].*)");
    private static final Pattern EVENT_BRIEF =
            Pattern.compile("^[A-Z]/\\[?([^/(\\]\\s]+)\\]?\\s*\\(\\s*(\\d+)\\):\\s*\\[(.*)\\]\\s*$");

    private static final Set<String> PROTECTED_PACKAGES = new HashSet<>(Arrays.asList(
            "android",
            "system",
            "com.android.providers.media",
            "com.android.providers.settings",
            "com.fahadali.oneos",
            "com.fahadali.oneos.guest"
    ));

    private static final Set<String> PRESERVE_CE_TOP_LEVEL =
            Collections.unmodifiableSet(new HashSet<>(Collections.singletonList("lib")));

    private OneOSAppDataWatch() {
    }

    public static final class PackageEntry {
        public final String pkg;
        public final int uid;
        public final String seinfo;

        public PackageEntry(String pkg, int uid, String seinfo) {
            this.pkg = pkg;
            this.uid = uid;
            this.seinfo = seinfo == null ? "" : seinfo;
        }
    }

    public enum ClearKind {
        FULL,
        CACHE,
        CODE_CACHE
    }

    public static final class ClearRequest {
        public final String pkg;
        public final int flags;
        public final ClearKind kind;

        public ClearRequest(String pkg, int flags, ClearKind kind) {
            this.pkg = pkg;
            this.flags = flags;
            this.kind = kind;
        }
    }

    public static final class RootPaths {
        public final File packagesList;
        public final File userCeRoot;
        public final File userDeRoot;
        public final File androidExternalRoot;
        public final File profilesRoot;
        public final File appRoot;

        public RootPaths(
                File packagesList,
                File userCeRoot,
                File userDeRoot,
                File androidExternalRoot,
                File profilesRoot,
                File appRoot) {
            this.packagesList = packagesList;
            this.userCeRoot = userCeRoot;
            this.userDeRoot = userDeRoot;
            this.androidExternalRoot = androidExternalRoot;
            this.profilesRoot = profilesRoot;
            this.appRoot = appRoot;
        }

        public static RootPaths androidDefaults() {
            return new RootPaths(
                    new File("/data/system/packages.list"),
                    new File("/data/user/0"),
                    new File("/data/user_de/0"),
                    new File("/data/media/0/Android"),
                    new File("/data/misc/profiles"),
                    new File("/data/app"));
        }
    }

    public interface FsOps {
        int statUid(File file);
        String getSeContext(File file);
        void chownRecursive(File target, int uid, int gid);
        void chmod(File target, int mode);
        void chconRecursive(File target, String context);
    }

    public static final class AndroidFsOps implements FsOps {
        private static final int CHCON_TIMEOUT_SEC = 5;

        @Override
        public int statUid(File file) {
            if (file == null) {
                return -1;
            }
            try {
                StructStat st = Os.lstat(file.getPath());
                return st != null ? st.st_uid : -1;
            } catch (Throwable ignored) {
                return -1;
            }
        }

        @Override
        public String getSeContext(File file) {
            if (file == null || isSymlink(file.toPath())) {
                return null;
            }
            try {
                byte[] raw = Os.getxattr(file.getPath(), "security.selinux");
                if (raw == null || raw.length == 0) {
                    return null;
                }
                int len = raw.length;
                while (len > 0 && raw[len - 1] == 0) {
                    len--;
                }
                return len > 0 ? new String(raw, 0, len, StandardCharsets.US_ASCII) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public void chownRecursive(File target, int uid, int gid) {
            if (target == null) {
                return;
            }
            chownTreeInternal(target, uid, gid);
        }

        private static void chownTreeInternal(File node, int uid, int gid) {
            if (node == null) {
                return;
            }
            try {
                Os.lchown(node.getPath(), uid, gid);
            } catch (Throwable ignored) {
            }
            if (isSymlink(node.toPath())) {
                return;
            }
            if (node.isDirectory()) {
                File[] children = node.listFiles();
                if (children != null) {
                    for (File child : children) {
                        chownTreeInternal(child, uid, gid);
                    }
                }
            }
        }

        @Override
        public void chmod(File target, int mode) {
            if (target == null || isSymlink(target.toPath())) {
                return;
            }
            try {
                Os.chmod(target.getPath(), mode);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void chconRecursive(File target, String context) {
            if (target == null || context == null || context.isEmpty() || !target.exists()
                    || isSymlink(target.toPath())) {
                return;
            }
            if (chconBinary(target, context)) {
                return;
            }
            setxattrTreeInternal(target, context);
        }

        private static boolean chconBinary(File target, String context) {
            String bin = new File("/system/bin/chcon").isFile() ? "/system/bin/chcon"
                    : (new File("/data/oneos_bin/busybox").isFile() ? "/data/oneos_bin/busybox" : null);
            if (bin == null) {
                return false;
            }
            Process proc = null;
            try {
                ProcessBuilder pb = bin.endsWith("busybox")
                        ? new ProcessBuilder(bin, "chcon", "-h", "-R", context, target.getPath())
                        : new ProcessBuilder(bin, "-h", "-R", context, target.getPath());
                pb.redirectErrorStream(true);
                proc = pb.start();
                try {
                    proc.getInputStream().close();
                } catch (IOException ignored) {
                }
                if (proc.waitFor(CHCON_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                    return proc.exitValue() == 0;
                }
            } catch (Throwable ignored) {
            } finally {
                if (proc != null) {
                    proc.destroyForcibly();
                }
            }
            return false;
        }

        private static void setxattrTreeInternal(File node, String context) {
            if (node == null || isSymlink(node.toPath())) {
                return;
            }
            try {
                byte[] bytes = (context + "\0").getBytes(StandardCharsets.US_ASCII);
                Os.setxattr(node.getPath(), "security.selinux", bytes, 0);
            } catch (Throwable ignored) {
            }
            if (node.isDirectory()) {
                File[] children = node.listFiles();
                if (children != null) {
                    for (File child : children) {
                        setxattrTreeInternal(child, context);
                    }
                }
            }
        }
    }

    public static boolean isSafePackageName(String pkg) {
        return pkg != null
                && !pkg.isEmpty()
                && pkg.length() <= 255
                && SAFE_PKG.matcher(pkg).matches();
    }

    public static boolean isSafeForOrphanRemoval(String pkg, int uid) {
        return isSafePackageName(pkg)
                && uid >= GUEST_APP_UID_MIN
                && !PROTECTED_PACKAGES.contains(pkg);
    }

    public static Map<String, PackageEntry> parsePackagesList(String content) {
        Map<String, PackageEntry> map = new LinkedHashMap<>();
        if (content == null || content.isEmpty()) {
            return map;
        }
        String[] lines = content.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            String pkg = parts[0];
            if (!isSafePackageName(pkg) && !"android".equals(pkg)) {
                continue;
            }
            int uid;
            try {
                uid = Integer.parseInt(parts[1]);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (uid < 0) {
                continue;
            }
            String seinfo = parts.length >= 5 ? parts[4] : "";
            map.put(pkg, new PackageEntry(pkg, uid, seinfo));
        }
        return map;
    }

    public static Map<String, PackageEntry> readPackagesList(File file) {
        if (file == null || !file.isFile() || isSymlink(file.toPath())) {
            return Collections.emptyMap();
        }
        try {
            byte[] data = Files.readAllBytes(file.toPath());
            return parsePackagesList(new String(data, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Collections.emptyMap();
        }
    }

    /**
     * Computes SELinux MCS level matching guest_prepare.sh app_data_labels().
     */
    public static String expectedSeContext(PackageEntry entry) {
        if (entry == null || entry.uid < ANDROID_APP_UID_MIN || entry.uid > GUEST_APP_UID_MAX) {
            return null;
        }
        Matcher m = SEINFO_SDK.matcher(entry.seinfo);
        if (!m.matches()) {
            return null;
        }
        String kind = m.group(1);
        String priv = m.group(2);
        int sdk;
        try {
            sdk = Integer.parseInt(m.group(3));
        } catch (NumberFormatException e) {
            return null;
        }
        if ("default".equals(kind) && priv == null && sdk >= 28) {
            int a = entry.uid - ANDROID_APP_UID_MIN;
            return "u:object_r:app_data_file:s0:c" + (a % 256)
                    + ",c" + (256 + ((a / 256) % 256)) + ",c512,c768";
        }
        return "u:object_r:app_data_file:s0:c512,c768";
    }

    static String resolveSeContextForDir(PackageEntry entry, FsOps ops, File dir) {
        String want = expectedSeContext(entry);
        if (want == null || ops == null || dir == null || !dir.exists()) {
            return want;
        }
        String cur = ops.getSeContext(dir);
        if (cur != null && cur.startsWith("u:object_r:privapp_data_file:")) {
            return cur;
        }
        if (cur != null && cur.endsWith("_data_file:s0")
                && !cur.startsWith("u:object_r:app_data_file:")
                && !cur.startsWith("u:object_r:shell_data_file:")
                && !cur.startsWith("u:object_r:system_data_file:")) {
            return cur;
        }
        return want;
    }

    public static ClearRequest parseEventLogLine(String line, int expectedPid, Set<String> acceptedTags) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        Matcher m = EVENT_BRIEF.matcher(line.trim());
        if (!m.matches()) {
            return null;
        }
        String tag = m.group(1).trim();
        if (acceptedTags != null && !acceptedTags.contains(tag)) {
            return null;
        }
        int logPid;
        try {
            logPid = Integer.parseInt(m.group(2));
        } catch (NumberFormatException e) {
            return null;
        }
        if (expectedPid > 0 && logPid != expectedPid) {
            return null;
        }
        String[] fields = m.group(3).split(",", -1);
        if (fields.length != 3 && fields.length != 4) {
            return null;
        }
        String pkg = fields[2].trim();
        if (!isSafePackageName(pkg) || "android".equals(pkg)) {
            return null;
        }
        int flags;
        if (fields.length == 3) {
            flags = FLAG_STORAGE_CE | FLAG_STORAGE_DE | FLAG_STORAGE_EXTERNAL;
        } else {
            try {
                flags = Integer.parseInt(fields[3].trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if ((flags & FLAG_SKIP_CLEAR_MASK) != 0) {
            return null;
        }
        ClearKind kind;
        if ((flags & FLAG_CLEAR_CODE_CACHE_ONLY) != 0) {
            kind = ClearKind.CODE_CACHE;
        } else if ((flags & FLAG_CLEAR_CACHE_ONLY) != 0) {
            kind = ClearKind.CACHE;
        } else {
            kind = ClearKind.FULL;
        }
        return new ClearRequest(pkg, flags, kind);
    }

    static boolean isSymlink(Path path) {
        return path != null && Files.isSymbolicLink(path);
    }

    public static boolean safeClearDirectoryContents(File dir, Set<String> preserveTopLevelNames) {
        if (dir == null) {
            return false;
        }
        Path p = dir.toPath();
        if (isSymlink(p) || !dir.isDirectory()) {
            return false;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return false;
        }
        boolean ok = true;
        for (File child : children) {
            if (preserveTopLevelNames != null && preserveTopLevelNames.contains(child.getName())) {
                continue;
            }
            if (!safeDeleteTree(child)) {
                ok = false;
            }
        }
        return ok;
    }

    public static boolean safeDeleteTree(File target) {
        if (target == null) {
            return true;
        }
        Path p = target.toPath();
        if (isSymlink(p)) {
            try {
                return Files.deleteIfExists(p);
            } catch (IOException e) {
                return false;
            }
        }
        if (!target.exists()) {
            return true;
        }
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    safeDeleteTree(child);
                }
            }
        }
        try {
            return Files.deleteIfExists(p);
        } catch (IOException e) {
            return false;
        }
    }

    static void ensureDir(File dir, int uid, int gid, int mode, String seContext, FsOps ops) {
        if (dir == null || isSymlink(dir.toPath())) {
            return;
        }
        boolean created = false;
        if (!dir.exists()) {
            if (!dir.mkdirs()) {
                return;
            }
            created = true;
        }
        if (ops == null) {
            return;
        }
        int curUid = ops.statUid(dir);
        boolean realigned = curUid != -1 && curUid != uid;
        if (created || realigned) {
            ops.chownRecursive(dir, uid, gid);
            ops.chmod(dir, mode);
        }
        if (seContext != null) {
            String curCtx = created ? null : ops.getSeContext(dir);
            if (created || realigned || curCtx == null || !curCtx.equals(seContext)) {
                ops.chconRecursive(dir, seContext);
            }
        }
    }

    static boolean hasChildUidMismatch(File dir, int expectedUid, FsOps ops) {
        if (dir == null || ops == null || isSymlink(dir.toPath()) || !dir.isDirectory()) {
            return false;
        }
        int top = ops.statUid(dir);
        if (top != -1 && top != expectedUid) {
            return true;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return false;
        }
        for (File child : children) {
            if (isSymlink(child.toPath())) {
                continue;
            }
            int cuid = ops.statUid(child);
            if (cuid != -1 && cuid != expectedUid) {
                return true;
            }
            if (child.isDirectory() && ("cache".equals(child.getName()) || "code_cache".equals(child.getName()))) {
                File[] grand = child.listFiles();
                if (grand != null) {
                    for (File g : grand) {
                        if (!isSymlink(g.toPath())) {
                            int guid = ops.statUid(g);
                            if (guid != -1 && guid != expectedUid) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    public static void handleClearRequest(ClearRequest req, RootPaths roots, FsOps ops) {
        if (req == null || roots == null || !isSafePackageName(req.pkg) || PROTECTED_PACKAGES.contains(req.pkg)) {
            return;
        }
        Map<String, PackageEntry> pkgs = readPackagesList(roots.packagesList);
        PackageEntry entry = pkgs.get(req.pkg);
        if (entry == null) {
            return;
        }
        int flags = req.flags;
        boolean doCe = (flags & FLAG_STORAGE_CE) != 0;
        boolean doDe = (flags & FLAG_STORAGE_DE) != 0;
        boolean doExt = (flags & FLAG_STORAGE_EXTERNAL) != 0;
        if (!doCe && !doDe && !doExt) {
            doCe = doDe = doExt = true;
        }

        File ceDir = new File(roots.userCeRoot, req.pkg);
        File deDir = new File(roots.userDeRoot, req.pkg);
        File extDataDir = new File(new File(roots.androidExternalRoot, "data"), req.pkg);
        File curProfDir = new File(new File(new File(roots.profilesRoot, "cur"), "0"), req.pkg);

        String seCtx = expectedSeContext(entry);
        String ceCtx = seCtx != null ? resolveSeContextForDir(entry, ops, ceDir) : null;
        String deCtx = seCtx != null ? resolveSeContextForDir(entry, ops, deDir) : null;

        if (req.kind == ClearKind.FULL) {
            if (doCe) {
                safeClearDirectoryContents(ceDir, PRESERVE_CE_TOP_LEVEL);
                ensureDir(ceDir, entry.uid, entry.uid, 0700, ceCtx, ops);
                ensureDir(new File(ceDir, "cache"), entry.uid, entry.uid, 02771, ceCtx, ops);
                ensureDir(new File(ceDir, "code_cache"), entry.uid, entry.uid, 02771, ceCtx, ops);
            }
            if (doDe) {
                safeClearDirectoryContents(deDir, null);
                ensureDir(deDir, entry.uid, entry.uid, 0700, deCtx, ops);
                ensureDir(new File(deDir, "cache"), entry.uid, entry.uid, 02771, deCtx, ops);
                ensureDir(new File(deDir, "code_cache"), entry.uid, entry.uid, 02771, deCtx, ops);
            }
            if (doExt) {
                safeClearDirectoryContents(extDataDir, null);
                ensureDir(extDataDir, entry.uid, EXT_DATA_GID, 0770, null, ops);
                ensureDir(new File(extDataDir, "cache"), entry.uid, EXT_DATA_GID, 02771, null, ops);
            }
            safeClearDirectoryContents(curProfDir, null);
            ensureDir(curProfDir, entry.uid, entry.uid, 0771, null, ops);
        } else if (req.kind == ClearKind.CACHE) {
            if (doCe) {
                safeClearDirectoryContents(new File(ceDir, "cache"), null);
                ensureDir(new File(ceDir, "cache"), entry.uid, entry.uid, 02771, ceCtx, ops);
                safeClearDirectoryContents(new File(ceDir, "code_cache"), null);
                ensureDir(new File(ceDir, "code_cache"), entry.uid, entry.uid, 02771, ceCtx, ops);
            }
            if (doDe) {
                safeClearDirectoryContents(new File(deDir, "cache"), null);
                ensureDir(new File(deDir, "cache"), entry.uid, entry.uid, 02771, deCtx, ops);
                safeClearDirectoryContents(new File(deDir, "code_cache"), null);
                ensureDir(new File(deDir, "code_cache"), entry.uid, entry.uid, 02771, deCtx, ops);
            }
            if (doExt) {
                File extCache = new File(extDataDir, "cache");
                if (extCache.isDirectory() && !isSymlink(extCache.toPath())) {
                    safeClearDirectoryContents(extCache, null);
                    ensureDir(extCache, entry.uid, EXT_DATA_GID, 02771, null, ops);
                }
            }
        } else if (req.kind == ClearKind.CODE_CACHE) {
            if (doCe) {
                File cc = new File(ceDir, "code_cache");
                if (cc.isDirectory() && !isSymlink(cc.toPath())) {
                    safeClearDirectoryContents(cc, null);
                    ensureDir(cc, entry.uid, entry.uid, 02771, ceCtx, ops);
                }
            }
            if (doDe) {
                File cc = new File(deDir, "code_cache");
                if (cc.isDirectory() && !isSymlink(cc.toPath())) {
                    safeClearDirectoryContents(cc, null);
                    ensureDir(cc, entry.uid, entry.uid, 02771, deCtx, ops);
                }
            }
        }
        System.out.println("OneOSAppDataWatch: cleared " + req.kind + " for " + req.pkg
                + " (uid=" + entry.uid + ", flags=" + flags + ")");
        System.out.flush();
    }

    static boolean containsApk(File dir) {
        if (dir == null || isSymlink(dir.toPath()) || !dir.isDirectory()) {
            return false;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return false;
        }
        for (File f : files) {
            if (!isSymlink(f.toPath()) && f.isFile() && f.getName().endsWith(".apk")) {
                return true;
            }
        }
        return false;
    }

    static int removeOrphanedAppCodeDirs(File appRoot, String pkg) {
        if (appRoot == null || isSymlink(appRoot.toPath()) || !appRoot.isDirectory()
                || !isSafePackageName(pkg)) {
            return 0;
        }
        String prefix = pkg + "-";
        int removed = 0;
        File[] topEntries = appRoot.listFiles();
        if (topEntries == null) {
            return 0;
        }
        for (File top : topEntries) {
            if (isSymlink(top.toPath()) || !top.isDirectory()) {
                continue;
            }
            String topName = top.getName();
            if (topName.startsWith("~~")) {
                File[] children = top.listFiles();
                if (children != null) {
                    for (File child : children) {
                        if (!isSymlink(child.toPath())
                                && child.isDirectory()
                                && child.getName().startsWith(prefix)
                                && containsApk(child)
                                && safeDeleteTree(child)) {
                            removed++;
                        }
                    }
                }
                File[] remaining = top.listFiles();
                if (remaining != null && remaining.length == 0) {
                    top.delete();
                }
            } else if (topName.startsWith(prefix) && containsApk(top) && safeDeleteTree(top)) {
                removed++;
            }
        }
        return removed;
    }

    static void ensurePackageStorage(PackageEntry entry, boolean wipeStaleCache, RootPaths roots, FsOps ops) {
        String pkg = entry.pkg;
        int uid = entry.uid;
        String seCtx = expectedSeContext(entry);

        File ceDir = new File(roots.userCeRoot, pkg);
        File deDir = new File(roots.userDeRoot, pkg);
        File extData = new File(new File(roots.androidExternalRoot, "data"), pkg);
        File extMedia = new File(new File(roots.androidExternalRoot, "media"), pkg);
        File extObb = new File(new File(roots.androidExternalRoot, "obb"), pkg);
        File profCur = new File(new File(new File(roots.profilesRoot, "cur"), "0"), pkg);
        File profRef = new File(new File(new File(roots.profilesRoot, "ref"), "0"), pkg);

        if (wipeStaleCache) {
            safeClearDirectoryContents(new File(ceDir, "cache"), null);
            safeClearDirectoryContents(new File(ceDir, "code_cache"), null);
            safeClearDirectoryContents(new File(deDir, "cache"), null);
            safeClearDirectoryContents(new File(deDir, "code_cache"), null);
        }

        String ceCtx = seCtx != null ? resolveSeContextForDir(entry, ops, ceDir) : null;
        String deCtx = seCtx != null ? resolveSeContextForDir(entry, ops, deDir) : null;

        ensureDir(ceDir, uid, uid, 0771, ceCtx, ops);
        if ((uid >= GUEST_APP_UID_MIN || wipeStaleCache) && hasChildUidMismatch(ceDir, uid, ops)) {
            if (ops != null) {
                ops.chownRecursive(ceDir, uid, uid);
                if (ceCtx != null) {
                    ops.chconRecursive(ceDir, ceCtx);
                }
            }
        }
        ensureDir(deDir, uid, uid, 0700, deCtx, ops);
        if ((uid >= GUEST_APP_UID_MIN || wipeStaleCache) && hasChildUidMismatch(deDir, uid, ops)) {
            if (ops != null) {
                ops.chownRecursive(deDir, uid, uid);
                if (deCtx != null) {
                    ops.chconRecursive(deDir, deCtx);
                }
            }
        }

        ensureDir(extData, uid, EXT_DATA_GID, 0770, null, ops);
        ensureDir(extMedia, uid, EXT_DATA_GID, 0770, null, ops);
        ensureDir(extObb, uid, EXT_DATA_GID, 0770, null, ops);

        if (wipeStaleCache) {
            safeClearDirectoryContents(profCur, null);
            safeClearDirectoryContents(profRef, null);
        }
        ensureDir(profCur, uid, uid, 0771, null, ops);
        ensureDir(profRef, uid, uid, 0771, null, ops);
    }

    public static void handlePackagesDiff(
            Map<String, PackageEntry> prev,
            Map<String, PackageEntry> cur,
            RootPaths roots,
            FsOps ops) {
        if (roots == null || cur == null || cur.size() < MIN_VALID_PACKAGES) {
            return;
        }
        if (prev != null && !prev.isEmpty()) {
            for (PackageEntry old : prev.values()) {
                if (cur.containsKey(old.pkg) || !isSafeForOrphanRemoval(old.pkg, old.uid)) {
                    continue;
                }
                safeDeleteTree(new File(roots.userCeRoot, old.pkg));
                safeDeleteTree(new File(roots.userDeRoot, old.pkg));
                safeDeleteTree(new File(new File(roots.androidExternalRoot, "data"), old.pkg));
                safeDeleteTree(new File(new File(roots.androidExternalRoot, "media"), old.pkg));
                safeDeleteTree(new File(new File(roots.androidExternalRoot, "obb"), old.pkg));
                safeDeleteTree(new File(new File(new File(roots.profilesRoot, "cur"), "0"), old.pkg));
                safeDeleteTree(new File(new File(new File(roots.profilesRoot, "ref"), "0"), old.pkg));
                safeDeleteTree(new File(new File(roots.profilesRoot, "ref"), old.pkg));
                int apksRemoved = removeOrphanedAppCodeDirs(roots.appRoot, old.pkg);
                System.out.println("OneOSAppDataWatch: removed uninstalled data for " + old.pkg
                        + " (oldUid=" + old.uid + ", oldCodeDirs=" + apksRemoved + ")");
                System.out.flush();
            }
        }

        for (PackageEntry entry : cur.values()) {
            PackageEntry old = prev == null ? null : prev.get(entry.pkg);
            boolean newlyAdded = prev != null && !prev.isEmpty() && old == null;
            boolean uidChanged = old != null && old.uid != entry.uid;

            if (newlyAdded && entry.uid >= GUEST_APP_UID_MIN && !PROTECTED_PACKAGES.contains(entry.pkg) && ops != null) {
                File ceDir = new File(roots.userCeRoot, entry.pkg);
                File deDir = new File(roots.userDeRoot, entry.pkg);
                int ceUid = ops.statUid(ceDir);
                int deUid = ops.statUid(deDir);
                boolean staleCe = ceUid != -1 && ceUid != entry.uid;
                boolean staleDe = deUid != -1 && deUid != entry.uid;
                if (staleCe || staleDe) {
                    if (staleCe) {
                        safeClearDirectoryContents(ceDir, null);
                    }
                    if (staleDe) {
                        safeClearDirectoryContents(deDir, null);
                    }
                    File extData = new File(new File(roots.androidExternalRoot, "data"), entry.pkg);
                    int extUid = ops.statUid(extData);
                    if (extUid != -1 && extUid != entry.uid) {
                        safeClearDirectoryContents(extData, null);
                    }
                    safeClearDirectoryContents(
                            new File(new File(new File(roots.profilesRoot, "cur"), "0"), entry.pkg), null);
                    System.out.println("OneOSAppDataWatch: wiped stale pre-reinstall data for "
                            + entry.pkg + " (newUid=" + entry.uid + ")");
                    System.out.flush();
                }
            }

            if (old == null || uidChanged) {
                ensurePackageStorage(entry, uidChanged, roots, ops);
            }
        }
    }

    static Set<String> buildClearEventTags() {
        Set<String> tags = new HashSet<>();
        tags.add("am_clear_app_data_caller");
        tags.add(String.valueOf(TAG_AM_CLEAR_APP_DATA_CALLER));
        tags.add(String.valueOf(TAG_OPLUS_CLEAR_APP_DATA));
        try {
            String t1 = EventLog.getTagName(TAG_AM_CLEAR_APP_DATA_CALLER);
            if (t1 != null && !t1.isEmpty()) {
                tags.add(t1);
            }
        } catch (Throwable ignored) {
        }
        try {
            String t2 = EventLog.getTagName(TAG_OPLUS_CLEAR_APP_DATA);
            if (t2 != null && !t2.isEmpty()) {
                tags.add(t2);
            }
        } catch (Throwable ignored) {
        }
        return tags;
    }

    static String resolveTagName(int tagId) {
        try {
            String name = EventLog.getTagName(tagId);
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static boolean shouldDeduplicate(Map<String, Long> recentClears, ClearRequest req, long nowMs) {
        if (recentClears == null || req == null) {
            return false;
        }
        String key = req.pkg + ":" + req.kind.name();
        Long prevAt = recentClears.get(key);
        if (prevAt != null && (nowMs - prevAt.longValue()) < DEDUP_WINDOW_MS) {
            return true;
        }
        recentClears.put(key, nowMs);
        if (recentClears.size() > 64) {
            List<String> stale = new ArrayList<>();
            for (Map.Entry<String, Long> e : recentClears.entrySet()) {
                if ((nowMs - e.getValue().longValue()) > DEDUP_WINDOW_MS * 4) {
                    stale.add(e.getKey());
                }
            }
            for (String k : stale) {
                recentClears.remove(k);
            }
        }
        return false;
    }

    private static void runEventLogLoop(int guestPid, RootPaths roots, FsOps ops) {
        File guestProc = new File("/proc/" + guestPid);
        Set<String> acceptedTags = buildClearEventTags();
        String tag30120 = resolveTagName(TAG_AM_CLEAR_APP_DATA_CALLER);
        String tag39000 = resolveTagName(TAG_OPLUS_CLEAR_APP_DATA);
        Map<String, Long> recentClears = new HashMap<>();

        while (guestProc.exists()) {
            long startMs = System.currentTimeMillis();
            String since = (startMs / 1000L) + "." + String.format(Locale.US, "%03d", startMs % 1000L);
            List<String> cmd = new ArrayList<>();
            cmd.add("/system/bin/logcat");
            cmd.add("-b");
            cmd.add("events");
            cmd.add("-v");
            cmd.add("brief");
            cmd.add("-T");
            cmd.add(since);
            if (guestPid > 0) {
                cmd.add("--pid=" + guestPid);
            }
            if (tag39000 != null) {
                cmd.add("-s");
                cmd.add(tag30120 != null ? tag30120 : "am_clear_app_data_caller");
                cmd.add(tag39000);
            }

            Process proc = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                proc = pb.start();
                final Process activeProc = proc;
                Thread guard = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        while (guestProc.exists() && activeProc.isAlive()) {
                            try {
                                Thread.sleep(2000L);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                        if (!guestProc.exists()) {
                            activeProc.destroy();
                        }
                    }
                }, "oneos-appdata-logcat-guard");
                guard.setDaemon(true);
                guard.start();

                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && guestProc.exists()) {
                        if (line.indexOf("clear_app_data") < 0
                                && line.indexOf("30120") < 0
                                && line.indexOf("39000") < 0
                                && (tag30120 == null || line.indexOf(tag30120) < 0)
                                && (tag39000 == null || line.indexOf(tag39000) < 0)) {
                            continue;
                        }
                        ClearRequest req = parseEventLogLine(line, guestPid, acceptedTags);
                        if (req == null) {
                            continue;
                        }
                        long now = System.currentTimeMillis();
                        if (!shouldDeduplicate(recentClears, req, now)) {
                            handleClearRequest(req, roots, ops);
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("OneOSAppDataWatch: event stream error: " + t);
                System.out.flush();
            } finally {
                if (proc != null) {
                    proc.destroyForcibly();
                }
            }
            if (guestProc.exists()) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }
    }

    public static void runLoop(final int guestPid) {
        final RootPaths roots = RootPaths.androidDefaults();
        final FsOps ops = new AndroidFsOps();
        final File guestProc = new File("/proc/" + guestPid);
        final File systemDir = roots.packagesList.getParentFile();

        System.out.println("OneOSAppDataWatch: watching " + roots.packagesList.getPath()
                + " and clear events for guest " + guestPid);
        System.out.flush();

        Thread eventThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runEventLogLoop(guestPid, roots, ops);
            }
        }, "oneos-appdata-events");
        eventThread.setDaemon(true);
        eventThread.start();

        Map<String, PackageEntry> prev = readPackagesList(roots.packagesList);
        if (prev.size() >= MIN_VALID_PACKAGES) {
            handlePackagesDiff(Collections.<String, PackageEntry>emptyMap(), prev, roots, ops);
        } else {
            prev = Collections.emptyMap();
        }

        while (guestProc.exists()) {
            if (systemDir == null || !systemDir.isDirectory()) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException ignored) {
                    return;
                }
                continue;
            }

            final Object lock = new Object();
            final boolean[] dirty = new boolean[] { true };
            final boolean[] dirGone = new boolean[] { false };
            int mask = FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE
                    | FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
            FileObserver observer = new FileObserver(systemDir, mask) {
                @Override
                public void onEvent(int event, String path) {
                    int ev = event & FileObserver.ALL_EVENTS;
                    if ((ev & (FileObserver.DELETE_SELF | FileObserver.MOVE_SELF)) != 0) {
                        synchronized (lock) {
                            dirGone[0] = true;
                            lock.notifyAll();
                        }
                        return;
                    }
                    if ("packages.list".equals(path)) {
                        synchronized (lock) {
                            dirty[0] = true;
                            lock.notifyAll();
                        }
                    }
                }
            };

            try {
                observer.startWatching();
                while (guestProc.exists() && systemDir.isDirectory()) {
                    boolean runNow;
                    synchronized (lock) {
                        if (dirGone[0]) {
                            break;
                        }
                        if (!dirty[0]) {
                            try {
                                lock.wait(5000L);
                            } catch (InterruptedException ignored) {
                                return;
                            }
                        }
                        if (dirGone[0]) {
                            break;
                        }
                        runNow = dirty[0];
                        dirty[0] = false;
                    }
                    if (!runNow) {
                        continue;
                    }
                    Map<String, PackageEntry> cur = readPackagesList(roots.packagesList);
                    if (cur.size() < MIN_VALID_PACKAGES) {
                        continue;
                    }
                    boolean hasPossibleRemoval = false;
                    if (!prev.isEmpty()) {
                        for (String oldPkg : prev.keySet()) {
                            if (!cur.containsKey(oldPkg)) {
                                hasPossibleRemoval = true;
                                break;
                            }
                        }
                    }
                    if (hasPossibleRemoval) {
                        try {
                            Thread.sleep(150L);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        Map<String, PackageEntry> confirm = readPackagesList(roots.packagesList);
                        if (confirm.size() < MIN_VALID_PACKAGES) {
                            continue;
                        }
                        cur = confirm;
                    }
                    handlePackagesDiff(prev, cur, roots, ops);
                    prev = cur;
                }
            } catch (Throwable t) {
                System.out.println("OneOSAppDataWatch: observer error: " + t);
                System.out.flush();
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException ignored) {
                    return;
                }
            } finally {
                try {
                    observer.stopWatching();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
