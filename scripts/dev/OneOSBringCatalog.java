import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Bring apps catalog the OneOS app sends at every launch (BringAppsJob.sendCatalog, BringCatalog.text),
 * for a session started over adb: same candidates, same line format, written to args[0] for the root verb
 * `bring-catalog`. Runs in One UI through app_process as root.
 */
public final class OneOSBringCatalog {
    private static final Pattern PACKAGE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");
    private static final Pattern SYSTEM_APK = Pattern.compile(
            "^/(?:data/app|(?:system(?:/system_ext|/product|/vendor|/odm)?|system_ext|product|vendor|odm)/(?:app|priv-app))/[A-Za-z0-9._~+=/-]+\\.apk$");
    private static final Set<String> NEVER = new HashSet<>(Arrays.asList(
            "com.fahadali.oneos", "com.fahadali.oneos.guest", "com.fahadali.oneos.probe", "me.weishu.kernelsu",
            "com.rifsxd.ksunext", "com.sukisu.ultra", "app.kitsusu.manager", "com.topjohnwu.magisk"));
    private static final int MAX_APPS = 1600, MAX_USER_APPS = 400, MAX_BYTES = 4 * 1024 * 1024, MAX_LABEL = 80;

    private static final class Entry {
        String pkg, label;
        byte[] png;
        boolean system;
    }

    private static String label(String raw, String pkg) {
        StringBuilder sb = new StringBuilder();
        boolean space = true;
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            boolean blank = Character.isISOControl(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp);
            if (blank) {
                if (!space) sb.append(' ');
                space = true;
            } else {
                sb.appendCodePoint(cp);
                space = false;
            }
        }
        String s = sb.toString().trim();
        if (s.codePointCount(0, s.length()) > MAX_LABEL) s = s.substring(0, s.offsetByCodePoints(0, MAX_LABEL)).trim();
        return s.isEmpty() ? pkg : s;
    }

    private static int plain;

    private static java.lang.reflect.Method find(Object o, String name, int params) {
        for (java.lang.reflect.Method m : o.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == params) return m;
        }
        throw new IllegalStateException(name);
    }

    private static boolean portable(String path) {
        if (path == null || !SYSTEM_APK.matcher(path).matches()) return false;
        String[] parts = path.split("/");
        for (int i = 1; i < parts.length; i++) if (parts[i].isEmpty() || parts[i].startsWith(".")) return false;
        return true;
    }

    public static void main(String[] args) throws Exception {
        // No ActivityThread.systemMain here: in One UI it aborts in the font set-up of a process zygote did not
        // start. The package service is asked directly, and each app's label and icon are read from its APK.
        Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "package");
        Object ipm = Class.forName("android.content.pm.IPackageManager$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
        Set<String> launchable = new HashSet<>();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Object slice = find(ipm, "queryIntentActivities", 4).invoke(ipm, main, null, 0L, 0);
        for (Object r : (List<?>) slice.getClass().getMethod("getList").invoke(slice)) {
            ResolveInfo ri = (ResolveInfo) r;
            if (ri.activityInfo != null) launchable.add(ri.activityInfo.packageName);
        }
        Object apps = find(ipm, "getInstalledApplications", 2).invoke(ipm, 0L, 0);
        int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        List<Entry> entries = new ArrayList<>();
        for (Object o : (List<?>) apps.getClass().getMethod("getList").invoke(apps)) {
            ApplicationInfo ai = (ApplicationInfo) o;
            String pkg = ai.packageName;
            boolean system = (ai.flags & systemFlags) != 0;
            if (ai.uid < 10000 || !PACKAGE.matcher(pkg).matches() || !(system || launchable.contains(pkg)) || NEVER.contains(pkg)
                    || (system && !portable(ai.sourceDir))) continue;
            Entry e = new Entry();
            e.pkg = pkg;
            e.system = system;
            android.content.res.Resources res = null;
            try {
                android.content.res.AssetManager am = android.content.res.AssetManager.class.getDeclaredConstructor().newInstance();
                android.content.res.AssetManager.class.getMethod("addAssetPath", String.class).invoke(am, ai.sourceDir);
                res = new android.content.res.Resources(am, new android.util.DisplayMetrics(), new android.content.res.Configuration());
            } catch (Throwable t) {
                // the package name and no icon
            }
            String l = ai.nonLocalizedLabel != null ? ai.nonLocalizedLabel.toString() : null;
            if (l == null && res != null && ai.labelRes != 0) {
                try { l = String.valueOf(res.getText(ai.labelRes)); } catch (Throwable t) { l = null; }
            }
            e.label = label(l == null || l.trim().isEmpty() ? pkg : l, pkg);
            if (!system) {
                try {
                    Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                    Drawable d = res.getDrawable(ai.icon, null);
                    d.setBounds(0, 0, 96, 96);
                    d.draw(new Canvas(bmp));
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
                    e.png = bo.toByteArray();
                } catch (Throwable t) {
                    e.png = null;
                }
                if (e.png == null || e.png.length == 0) {
                    // A plain grey square: the root verb wants an icon for a user app.
                    Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(0xff808080);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
                    e.png = bo.toByteArray();
                    plain++;
                }
            }
            entries.add(e);
        }
        entries.sort(Comparator.<Entry, Boolean>comparing(e -> !e.system).thenComparing(e -> e.label.toLowerCase()).thenComparing(e -> e.pkg));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Set<String> seen = new HashSet<>();
        int users = 0, systems = 0;
        for (Entry e : entries) {
            if (seen.size() >= MAX_APPS) break;
            if (seen.contains(e.pkg) || (!e.system && users >= MAX_USER_APPS)) continue;
            String icon = e.system ? "-\tsystem" : Base64.getEncoder().encodeToString(e.png);
            byte[] line = (e.pkg + "\t" + e.label + "\t" + icon + "\n").getBytes(StandardCharsets.UTF_8);
            if (out.size() + line.length > MAX_BYTES) continue;
            seen.add(e.pkg);
            out.write(line);
            if (e.system) systems++; else users++;
        }
        try (FileOutputStream f = new FileOutputStream(args[0])) {
            f.write(out.toByteArray());
        }
        System.out.println("catalog: " + users + " user apps, " + systems + " system apps, " + out.size() + " bytes, " + plain + " plain icons");
        System.exit(0);
    }
}
