import android.content.AttributionSource;
import android.content.ContentValues;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.IBinder;
import android.os.SystemClock;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * OneOS (ColorOS): Bulk-seeds OPPO's AppFeatureProvider (config_feature.db) from the guest image's
 * /my_stock, /my_product, and /my_region /etc/extension/*.xml files.
 *
 * Why needed:
 * OPPO's OplusCfgFilePolicy reads System.getenv("CUST_LEVEL_LIST"), which OneOS intentionally omits
 * so kernel-dependent oplus-feature hardware flags are not loaded wholesale. Without CUST_LEVEL_LIST,
 * AppFeatureProvider.onCreate() -> ConfigManager.initFeatureConfig() finds zero XML files and wipes
 * app_feature empty on every boot, disabling ColorOS 17's Liquid Glass / Spotlight materials
 * (com.oplus.appcompat.texture_effect.Enable, com.oplus.systemui.enable_lightfeature_notificationshade,
 * com.oplus.systemui.livealert_effect_light.enable), Lockscreen immersive Live Cover media player
 * (com.oplus.systemui.media_immersive_fullscreen), and online/mountain Flux themes
 * (com.oplus.wallpapers.online_wallpaper.host, com.oplus.wallpapers.weather_mountain_wallpaper).
 */
public final class OneOSAppFeatureSeed {
    private static final String AUTHORITY =
            "com.oplus.customize.coreapp.configmanager.configprovider.AppFeatureProvider";
    private static final String TABLE_PATH = "content://" + AUTHORITY + "/app_feature";

    /**
     * Features probed dynamically against real host sysfs nodes in guest_start.sh; never seeded
     * unconditionally from static image XMLs, and preserved if already present in config_feature.db.
     */
    private static final Set<String> PRESERVE_DYNAMIC_KEYS = new HashSet<>(Arrays.asList(
            "com.oplus.fullscene_plc_charge.support",
            "oplus.power.onwirelesscharger.support",
            "oplus.power.wirelesschgwhenwired.support",
            "os.charge.settings.wirelesscharge.support",
            "os.charge.settings.wirelesscharging.power",
            "os.charge.settings.wirelesschargingcoil.position"
    ));

    /**
     * Features unsafe, region-locked, telemetry-heavy, or broken in the guest container; never seeded
     * from static XMLs AND actively purged if left over in config_feature.db from an earlier session:
     * - com.oplus.pm.custom_uninstall_apps: package uninstall rules meant for stock OTA layout.
     * - com.oplus.battery.power_save_mode_tile: hides SystemUI's working built-in OplusBatterySaverTile
     *   ("battery") in favor of PowerSaveTileService, which makes the Power Saving QS tile vanish.
     * - India/region Pantanal/Metis/SmartAnalysis/FluidSeeding keys: wake up com.oplus.metis background
     *   clipboard snooping (triggering "App Services pasted from clipboard" toasts on every copy) and
     *   download Asia/IN TikTok rules (com.ss.android.ugc.trill) that pop up broken Fluid Cloud install
     *   prompts even when Global TikTok is already installed.
     * - US/regional call-recording blocks and India region/telemetry overrides.
     */
    private static final Set<String> FORBIDDEN_KEYS = new HashSet<>(Arrays.asList(
            "com.oplus.pm.custom_uninstall_apps",
            "com.oplus.battery.power_save_mode_tile",
            "com.android.launcher.REGION_NAME",
            "com.oplus.bootreg_region_in",
            "com.oplus.bootreg.default_language",
            "com.android.settings.in_version",
            "com.android.phone.simsettings.domestic_demand_region",
            "com.android.phone.no_display_record",
            "com.android.incallui.no_display_record",
            "com.android.incallui.not_support_record",
            "com.oplus.soundrecorder.no_display_record",
            "com.oplus.aipaint.area",
            "wallpaper.live.india_wallpaper.show"
    ));

    private static final String[] FORBIDDEN_PREFIXES = new String[] {
            "com.oplus.pantanal.",
            "com.oplus.smartanalysis.",
            "com.oplus.gleanerservice.",
            "com.oplus.systemui.fluid_seeding_",
            "com.oplus.eap.",
            "com.oplus.dcs.",
            "com.oplus.logkit.",
            "dft.logkit.",
            "com.oplus.ota.",
            "com.oplus.romupdate.",
            "com.oplusos.sau.",
            "com.oplus.sau.",
            "com.oplus.cosa.",
            "com.oneplus.membership.",
            "com.oplus.daydreamvideo.",
            "com.oplus.cota.",
            "com.coloros.activation.",
            "com.oplus.lockassistant.",
            "com.oplus.aimemory.",
            "com.oplus.aiunit.",
            "com.oplus.aiassistant.",
            "com.oplus.aiwriter.",
            "com.heytap.ocsp.",
            "com.redteamobile.",
            "com.oplus.ambient.livealert.flight_"
    };

    /**
     * Only safe visual/theme/UX/device-capability features may be imported from /my_region/etc/extension,
     * which on global/IN images (e.g. Find X9 Ultra IN) otherwise carries 140+ India cloud/telemetry/
     * OneTrace/Pantanal/Flipkart/Hindi-ASR overrides.
     */
    private static final String[] REGION_ALLOW_PREFIXES = new String[] {
            "com.oplus.wallpapers.online_wallpaper.",
            "com.oplus.uxdesign.",
            "com.oplus.aod.",
            "com.oplus.googlepay.",
            "com.oplus.weather.service.",
            "com.oplus.omoji."
    };

    private static final Set<String> REGION_ALLOW_KEYS = new HashSet<>(Arrays.asList(
            "com.android.systemui.support_black_screen",
            "com.oplus.battery.one_key_power_save",
            "com.oplus.battery.low_battery_message",
            "com.oplus.wirelesssettings.customize_cast_support",
            "com.oplus.floatassistant.air_view_enable",
            "com.oplus.calculator.rate_address",
            "com.oplus.compass.altitude_address",
            "com.android.settings.screen_physics_size_cm"
    ));

    public static boolean isForbiddenKey(String name) {
        if (name == null || name.isEmpty()) {
            return true;
        }
        if (FORBIDDEN_KEYS.contains(name)) {
            return true;
        }
        for (String p : FORBIDDEN_PREFIXES) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isAllowedRegionKey(String name) {
        if (name == null || name.isEmpty() || isForbiddenKey(name)) {
            return false;
        }
        if (REGION_ALLOW_KEYS.contains(name)) {
            return true;
        }
        for (String p : REGION_ALLOW_PREFIXES) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    public static final class FeatureEntry {
        public final String name;
        public final String parameters;
        public final String lists;

        public FeatureEntry(String name, String parameters, String lists) {
            this.name = name;
            this.parameters = parameters;
            this.lists = lists;
        }
    }

    public static void main(String[] args) throws Exception {
        String rootPath = "/";
        String regionOverride = null;
        boolean panoramicAod = false;
        boolean dumpOnly = false;
        int watchGuestPid = -1;

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--root".equals(a) && i + 1 < args.length) {
                rootPath = args[++i];
            } else if ("--region".equals(a) && i + 1 < args.length) {
                regionOverride = args[++i];
            } else if ("--panoramic-aod".equals(a)) {
                panoramicAod = true;
            } else if ("--dump".equals(a)) {
                dumpOnly = true;
            } else if ("--watch".equals(a) && i + 1 < args.length) {
                watchGuestPid = Integer.parseInt(args[++i]);
            }
        }

        if (watchGuestPid > 0) {
            runWatch(watchGuestPid);
            return;
        }

        String region = regionOverride != null ? sanitizeRegion(regionOverride) : detectRegion();
        Map<String, FeatureEntry> merged = loadAllFeatures(new File(rootPath), region, panoramicAod);

        if (dumpOnly) {
            for (FeatureEntry e : merged.values()) {
                System.out.println(e.name + "\t"
                        + (e.parameters != null ? e.parameters : "NULL") + "\t"
                        + (e.lists != null ? e.lists : "NULL"));
            }
            return;
        }

        if (merged.isEmpty()) {
            System.out.println("EMPTY region=" + region);
            return;
        }

        seedToProvider(merged, region);
    }

    public static Map<String, FeatureEntry> loadAllFeatures(
            File rootDir, String region, boolean panoramicAod) throws Exception {
        Map<String, FeatureEntry> map = new LinkedHashMap<>();
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(false);
        DocumentBuilder builder = dbf.newDocumentBuilder();

        loadExtensionDir(builder, new File(rootDir, "my_stock/etc/extension"), map, false);
        File prodExt = new File(rootDir, "my_product/etc/extension");
        loadExtensionDir(builder, prodExt, map, false);
        if (region != null && !region.isEmpty()) {
            File dyn = new File(new File(prodExt, region), "appfeature.country.dynamic_features.xml");
            if (dyn.isFile() && dyn.canRead()) {
                parseXmlFile(builder, dyn, map, false);
            }
        }
        loadExtensionDir(builder, new File(rootDir, "my_region/etc/extension"), map, true);

        File gameSettingsFallback = new File(rootDir, "my_stock/etc/sys_gamespace_gamesettings_fallback.xml");
        if (gameSettingsFallback.isFile() && !map.containsKey("com.coloros.gamesettings.support")) {
            map.put("com.coloros.gamesettings.support",
                    new FeatureEntry("com.coloros.gamesettings.support", "boolean:true", null));
        }

        if (panoramicAod) {
            map.put("com.oplus.systemui.panoramic_aod.enable",
                    new FeatureEntry("com.oplus.systemui.panoramic_aod.enable", "boolean:true", null));
        }
        return map;
    }

    private static void loadExtensionDir(
            DocumentBuilder builder, File dir, Map<String, FeatureEntry> map, boolean regionFiltered) {
        if (!dir.isDirectory() || !dir.canRead()) {
            return;
        }
        File mainXml = new File(dir, "com.oplus.app-features.xml");
        if (mainXml.isFile() && mainXml.canRead()) {
            parseXmlFile(builder, mainXml, map, regionFiltered);
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        List<File> featureFiles = new ArrayList<>();
        for (File f : children) {
            String n = f.getName();
            if (f.isFile() && f.canRead() && n.startsWith("feature_") && n.endsWith(".xml")) {
                featureFiles.add(f);
            }
        }
        Collections.sort(featureFiles);
        for (File f : featureFiles) {
            parseXmlFile(builder, f, map, regionFiltered);
        }
    }

    private static void parseXmlFile(
            DocumentBuilder builder, File file, Map<String, FeatureEntry> map, boolean regionFiltered) {
        try {
            byte[] raw = readAllBytes(file);
            int offset = 0;
            if (raw.length >= 3
                    && (raw[0] & 0xFF) == 0xEF
                    && (raw[1] & 0xFF) == 0xBB
                    && (raw[2] & 0xFF) == 0xBF) {
                offset = 3;
            }
            InputSource src = new InputSource(new InputStreamReader(
                    new ByteArrayInputStream(raw, offset, raw.length - offset),
                    StandardCharsets.UTF_8));
            Document doc = builder.parse(src);
            Element root = doc.getDocumentElement();
            if (root == null) {
                return;
            }
            String rootTag = root.getTagName();
            if (!"extend_features".equals(rootTag)) {
                return;
            }

            NodeList nodes = root.getChildNodes();
            for (int i = 0; i < nodes.getLength(); i++) {
                Node node = nodes.item(i);
                if (node.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                Element el = (Element) node;
                String tag = el.getTagName();
                if ("unavailable_app_feature".equals(tag)) {
                    String unavail = el.getAttribute("name").trim();
                    if (!unavail.isEmpty()) {
                        map.remove(unavail);
                    }
                    continue;
                }
                if (!"app_feature".equals(tag)) {
                    continue;
                }
                String name = el.getAttribute("name").trim();
                if (name.isEmpty()
                        || PRESERVE_DYNAMIC_KEYS.contains(name)
                        || isForbiddenKey(name)
                        || (regionFiltered && !isAllowedRegionKey(name))) {
                    continue;
                }

                String params = el.hasAttribute("args") ? el.getAttribute("args") : null;
                if (params != null && params.isEmpty()) {
                    params = null;
                }

                List<String> strItems = new ArrayList<>();
                NodeList sub = el.getChildNodes();
                int stringListChildCount = 0;
                for (int j = 0; j < sub.getLength(); j++) {
                    Node sn = sub.item(j);
                    if (sn.getNodeType() == Node.ELEMENT_NODE
                            && "StringList".equals(((Element) sn).getTagName())) {
                        stringListChildCount++;
                        String sarg = ((Element) sn).getAttribute("args");
                        if (sarg != null && !sarg.isEmpty()) {
                            strItems.add(sarg);
                        }
                    }
                }
                if (stringListChildCount == 1 && strItems.size() == 1 && strItems.get(0).indexOf(';') >= 0) {
                    String[] parts = strItems.get(0).split(";");
                    strItems.clear();
                    for (String part : parts) {
                        if (!part.isEmpty()) {
                            strItems.add(part);
                        }
                    }
                }
                String listsJson = strItems.isEmpty() ? null : toJsonArray(strItems);
                map.put(name, new FeatureEntry(name, params, listsJson));
            }
        } catch (Throwable t) {
            System.err.println("OneOSAppFeatureSeed: skip " + file + ": " + t);
        }
    }

    public static void runWatch(int guestPid) {
        final File guestProc = new File("/proc/" + guestPid);
        final Object lock = new Object();
        final boolean[] dirty = new boolean[] { true };
        final long[] lastEventMs = new long[] { SystemClock.uptimeMillis() };
        final long[] ignoreUntilMs = new long[] { 0L };
        final Map<String, FeatureEntry> lastKnownDynamic = new LinkedHashMap<>();

        String cachedRegion = null;
        boolean cachedPanoramic = false;
        Map<String, FeatureEntry> cachedMerged = null;

        Object iObs = null;
        Object contentService = null;
        try {
            ContentObserver co = new ContentObserver(null) {
                @Override
                public void onChange(boolean selfChange) {
                    markDirty(lock, dirty, lastEventMs, ignoreUntilMs);
                }
            };
            iObs = ContentObserver.class.getMethod("getContentObserver").invoke(co);
            contentService = tryRegisterContentObserver(iObs);
        } catch (Throwable t) {
            System.out.println("OneOSAppFeatureSeed: ContentObserver init failed: " + t);
            System.out.flush();
        }

        FileObserver fileObserver = null;
        boolean fileObsActive = false;
        try {
            File sysDir = new File("/data/system");
            if (sysDir.isDirectory()) {
                fileObserver = new FileObserver(sysDir, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
                    @Override
                    public void onEvent(int event, String path) {
                        if ("config_feature.db".equals(path)) {
                            markDirty(lock, dirty, lastEventMs, ignoreUntilMs);
                        }
                    }
                };
                fileObserver.startWatching();
                fileObsActive = true;
            }
        } catch (Throwable t) {
            System.out.println("OneOSAppFeatureSeed: FileObserver init failed: " + t);
            System.out.flush();
        }

        System.out.println("OneOSAppFeatureSeed: watching AppFeatureProvider for guest " + guestPid
                + " (contentObserver=" + (contentService != null)
                + " fileObserver=" + fileObsActive + ")");
        System.out.flush();

        boolean pendingRetry = false;
        try {
            while (guestProc.exists()) {
                boolean runNow;
                synchronized (lock) {
                    if (!dirty[0] && guestProc.exists()) {
                        try {
                            lock.wait(pendingRetry ? 5_000L : 15_000L);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    if (!guestProc.exists()) {
                        break;
                    }
                    if (dirty[0]) {
                        while (guestProc.exists()) {
                            long elapsed = SystemClock.uptimeMillis() - lastEventMs[0];
                            if (elapsed >= 400L) {
                                break;
                            }
                            long waitMs = Math.min(100L, 400L - elapsed);
                            if (waitMs > 0L) {
                                try {
                                    lock.wait(waitMs);
                                } catch (InterruptedException ignored) {
                                }
                            }
                        }
                        dirty[0] = false;
                        runNow = true;
                    } else {
                        runNow = pendingRetry;
                    }
                }
                if (!guestProc.exists()) {
                    break;
                }
                if (contentService == null && iObs != null) {
                    contentService = tryRegisterContentObserver(iObs);
                }
                if (!runNow) {
                    continue;
                }
                try {
                    boolean panoramic = new File("/data/oneos_panoramic_aod.sh").isFile();
                    String region = detectRegion();
                    if (cachedMerged == null || !region.equals(cachedRegion) || panoramic != cachedPanoramic) {
                        cachedMerged = loadAllFeatures(new File("/"), region, panoramic);
                        cachedRegion = region;
                        cachedPanoramic = panoramic;
                    }
                    if (cachedMerged.isEmpty()) {
                        pendingRetry = false;
                        continue;
                    }
                    pendingRetry = !syncOnce(guestProc, cachedMerged, region, lastKnownDynamic, ignoreUntilMs);
                } catch (Throwable t) {
                    pendingRetry = true;
                    System.out.println("OneOSAppFeatureSeed: watch sync failed: " + t);
                    System.out.flush();
                }
            }
        } finally {
            if (contentService != null && iObs != null) {
                try {
                    for (Method m : contentService.getClass().getMethods()) {
                        if ("unregisterContentObserver".equals(m.getName())
                                && m.getParameterTypes().length == 1) {
                            m.invoke(contentService, iObs);
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (fileObserver != null) {
                try {
                    fileObserver.stopWatching();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void markDirty(
            Object lock, boolean[] dirty, long[] lastEventMs, long[] ignoreUntilMs) {
        synchronized (lock) {
            long now = SystemClock.uptimeMillis();
            if (now < ignoreUntilMs[0]) {
                return;
            }
            dirty[0] = true;
            lastEventMs[0] = now;
            lock.notifyAll();
        }
    }

    private static Object tryRegisterContentObserver(Object iObs) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "content");
            if (b == null) {
                return null;
            }
            Class<?> stub = Class.forName("android.content.IContentService$Stub");
            Object cs = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            int sdk = targetSdkVersion();
            Uri uri = Uri.parse(TABLE_PATH);
            for (Method m : cs.getClass().getMethods()) {
                if (!"registerContentObserver".equals(m.getName())) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 5 && pt[0] == Uri.class && pt[1] == boolean.class) {
                    m.invoke(cs, uri, Boolean.TRUE, iObs, Integer.valueOf(0), Integer.valueOf(sdk));
                    return cs;
                }
            }
            for (Method m : cs.getClass().getMethods()) {
                if (!"registerContentObserver".equals(m.getName())) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 4 && pt[0] == Uri.class && pt[1] == boolean.class) {
                    m.invoke(cs, uri, Boolean.TRUE, iObs, Integer.valueOf(0));
                    return cs;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean syncOnce(
            File guestProc,
            Map<String, FeatureEntry> merged,
            String region,
            Map<String, FeatureEntry> lastKnownDynamic,
            long[] ignoreUntilMs) throws Exception {
        Uri uri = Uri.parse(TABLE_PATH);
        Class<?> amCls = Class.forName("android.app.ActivityManager");
        Object am = amCls.getMethod("getService").invoke(null);
        if (am == null) {
            return false;
        }
        Method getProvider = am.getClass().getMethod(
                "getContentProviderExternal", String.class, int.class, IBinder.class, String.class);
        Method removeProvider = am.getClass().getMethod(
                "removeContentProviderExternalAsUser", String.class, IBinder.class, int.class);

        Binder token = new Binder();
        Object provider = null;
        for (int attempt = 0; attempt < 10 && guestProc.exists(); attempt++) {
            Object holder = getProvider.invoke(am, AUTHORITY, Integer.valueOf(0), token, "*oneos*");
            if (holder != null) {
                provider = holder.getClass().getField("provider").get(holder);
                if (provider != null) {
                    break;
                }
            }
            Thread.sleep(500L);
        }
        if (provider == null) {
            return false;
        }

        try {
            AttributionSource attr = new AttributionSource.Builder(android.os.Process.myUid())
                    .setPackageName("com.android.shell")
                    .build();
            Method queryMethod = findQueryMethod(provider.getClass());
            Method deleteMethod = provider.getClass().getMethod(
                    "delete", AttributionSource.class, Uri.class, Bundle.class);
            Method bulkInsertMethod = findBulkInsertMethod(provider.getClass());
            Method insertMethod = provider.getClass().getMethod(
                    "insert", AttributionSource.class, Uri.class, ContentValues.class, Bundle.class);

            Map<String, FeatureEntry> existing = queryExisting(provider, queryMethod, attr, uri);
            if (allMatched(merged, existing)) {
                snapshotDynamicKeys(existing, lastKnownDynamic);
                return true;
            }

            Map<String, FeatureEntry> finalMap =
                    mergeWithPreservedDynamic(merged, existing, lastKnownDynamic);
            ignoreUntilMs[0] = SystemClock.uptimeMillis() + 1200L;
            ContentValues[] values = toContentValues(finalMap);
            deleteMethod.invoke(provider, attr, uri, null);
            int inserted = writeAll(provider, bulkInsertMethod, insertMethod, attr, uri, values);

            Thread.sleep(400L);
            Map<String, FeatureEntry> verify = queryExisting(provider, queryMethod, attr, uri);
            if (verify.size() < finalMap.size()) {
                deleteMethod.invoke(provider, attr, uri, null);
                inserted = writeAll(provider, bulkInsertMethod, insertMethod, attr, uri, values);
            }

            ignoreUntilMs[0] = SystemClock.uptimeMillis() + 500L;
            notifyUriChanged(uri);
            snapshotDynamicKeys(finalMap, lastKnownDynamic);
            System.out.println("OneOSAppFeatureSeed: restored count=" + merged.size()
                    + " inserted=" + inserted
                    + " dynamic=" + lastKnownDynamic.size()
                    + " region=" + region);
            System.out.flush();
            return true;
        } finally {
            try {
                removeProvider.invoke(am, AUTHORITY, token, Integer.valueOf(0));
            } catch (Throwable ignored) {
                if (ignored == null) {
                    System.err.print("");
                }
            }
        }
    }

    private static int targetSdkVersion() {
        return Build.VERSION.SDK_INT > 0 ? Build.VERSION.SDK_INT : 36;
    }

    private static void seedToProvider(Map<String, FeatureEntry> merged, String region) throws Exception {
        Uri uri = Uri.parse(TABLE_PATH);
        Class<?> amCls = Class.forName("android.app.ActivityManager");
        Method getService = amCls.getMethod("getService");
        Object am = getService.invoke(null);
        if (am == null) {
            throw new IllegalStateException("ActivityManager.getService() returned null");
        }
        Method getProvider = am.getClass().getMethod(
                "getContentProviderExternal", String.class, int.class, IBinder.class, String.class);
        Method removeProvider = am.getClass().getMethod(
                "removeContentProviderExternalAsUser", String.class, IBinder.class, int.class);

        Binder token = new Binder();
        Object provider = null;
        for (int attempt = 0; attempt < 30; attempt++) {
            Object holder = getProvider.invoke(am, AUTHORITY, Integer.valueOf(0), token, "*oneos*");
            if (holder != null) {
                provider = holder.getClass().getField("provider").get(holder);
                if (provider != null) {
                    break;
                }
            }
            Thread.sleep(500L);
        }
        if (provider == null) {
            throw new IllegalStateException("AppFeatureProvider unavailable after 15s");
        }

        try {
            AttributionSource attr = new AttributionSource.Builder(android.os.Process.myUid())
                    .setPackageName("com.android.shell")
                    .build();
            Method queryMethod = findQueryMethod(provider.getClass());
            Method deleteMethod = provider.getClass().getMethod(
                    "delete", AttributionSource.class, Uri.class, Bundle.class);
            Method bulkInsertMethod = findBulkInsertMethod(provider.getClass());
            Method insertMethod = provider.getClass().getMethod(
                    "insert", AttributionSource.class, Uri.class, ContentValues.class, Bundle.class);

            // Trigger lazy onCreate() if needed, then give ConfigManager's WorkHandler time
            // to complete its initial empty-CUST_LEVEL_LIST executeDeleteFeatureTable() pass.
            Map<String, FeatureEntry> initialRows = queryExisting(provider, queryMethod, attr, uri);
            if (initialRows.size() < merged.size()) {
                Thread.sleep(700L);
            }

            Map<String, FeatureEntry> existing = queryExisting(provider, queryMethod, attr, uri);
            if (allMatched(merged, existing)) {
                System.out.println("ALREADY_SEEDED count=" + merged.size()
                        + " total=" + existing.size() + " region=" + region);
                return;
            }

            Map<String, FeatureEntry> finalMap = mergeWithExisting(merged, existing);

            ContentValues[] values = toContentValues(finalMap);
            deleteMethod.invoke(provider, attr, uri, null);
            int inserted = writeAll(provider, bulkInsertMethod, insertMethod, attr, uri, values);

            // Guard against a late WorkHandler wipe racing with our first bulkInsert.
            Thread.sleep(500L);
            Map<String, FeatureEntry> verify = queryExisting(provider, queryMethod, attr, uri);
            if (verify.size() < finalMap.size()) {
                deleteMethod.invoke(provider, attr, uri, null);
                inserted = writeAll(provider, bulkInsertMethod, insertMethod, attr, uri, values);
            }

            notifyUriChanged(uri);
            System.out.println("SEEDED count=" + merged.size()
                    + " inserted=" + inserted + " region=" + region);
        } finally {
            try {
                removeProvider.invoke(am, AUTHORITY, token, Integer.valueOf(0));
            } catch (Throwable ignored) {
                if (ignored == null) {
                    System.err.print("");
                }
            }
        }
    }

    private static int writeAll(
            Object provider,
            Method bulkInsertMethod,
            Method insertMethod,
            AttributionSource attr,
            Uri uri,
            ContentValues[] values) throws Exception {
        if (bulkInsertMethod != null) {
            Object res = bulkInsertMethod.invoke(provider, attr, uri, values);
            if (res instanceof Integer && ((Integer) res).intValue() > 0) {
                return ((Integer) res).intValue();
            }
        }
        int count = 0;
        for (ContentValues cv : values) {
            Object r = insertMethod.invoke(provider, attr, uri, cv, null);
            if (r != null) {
                count++;
            }
        }
        return count;
    }

    private static ContentValues[] toContentValues(Map<String, FeatureEntry> map) {
        ContentValues[] arr = new ContentValues[map.size()];
        int idx = 0;
        for (FeatureEntry e : map.values()) {
            ContentValues cv = new ContentValues();
            cv.put("featurename", e.name);
            if (e.parameters != null) {
                cv.put("parameters", e.parameters);
            }
            if (e.lists != null) {
                cv.put("lists", e.lists);
            }
            arr[idx++] = cv;
        }
        return arr;
    }

    public static Map<String, FeatureEntry> mergeWithExisting(
            Map<String, FeatureEntry> merged, Map<String, FeatureEntry> existing) {
        Map<String, FeatureEntry> finalMap = new LinkedHashMap<>();
        for (Map.Entry<String, FeatureEntry> ex : existing.entrySet()) {
            String key = ex.getKey();
            if (!merged.containsKey(key) && !isForbiddenKey(key)) {
                finalMap.put(key, ex.getValue());
            }
        }
        finalMap.putAll(merged);
        return finalMap;
    }

    public static void snapshotDynamicKeys(
            Map<String, FeatureEntry> source, Map<String, FeatureEntry> target) {
        target.clear();
        if (source == null) {
            return;
        }
        for (Map.Entry<String, FeatureEntry> e : source.entrySet()) {
            String key = e.getKey();
            FeatureEntry val = e.getValue();
            if (PRESERVE_DYNAMIC_KEYS.contains(key) && val != null) {
                target.put(key, val);
            }
        }
    }

    public static Map<String, FeatureEntry> mergeWithPreservedDynamic(
            Map<String, FeatureEntry> merged,
            Map<String, FeatureEntry> existing,
            Map<String, FeatureEntry> lastKnownDynamic) {
        Map<String, FeatureEntry> out = mergeWithExisting(merged, existing);
        if (lastKnownDynamic != null) {
            for (Map.Entry<String, FeatureEntry> e : lastKnownDynamic.entrySet()) {
                String key = e.getKey();
                FeatureEntry val = e.getValue();
                if (PRESERVE_DYNAMIC_KEYS.contains(key)
                        && val != null
                        && !out.containsKey(key)
                        && !merged.containsKey(key)
                        && !isForbiddenKey(key)) {
                    out.put(key, val);
                }
            }
        }
        return out;
    }

    public static boolean allMatched(
            Map<String, FeatureEntry> expected, Map<String, FeatureEntry> actual) {
        for (String key : actual.keySet()) {
            if (isForbiddenKey(key)) {
                return false;
            }
        }
        if (actual.size() < expected.size()) {
            return false;
        }
        for (FeatureEntry exp : expected.values()) {
            FeatureEntry cur = actual.get(exp.name);
            if (cur == null) {
                return false;
            }
            if (!nullableEquals(exp.parameters, cur.parameters)
                    || !nullableEquals(exp.lists, cur.lists)) {
                return false;
            }
        }
        return true;
    }

    private static boolean nullableEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static Map<String, FeatureEntry> queryExisting(
            Object provider, Method queryMethod, AttributionSource attr, Uri uri) throws Exception {
        Map<String, FeatureEntry> out = new LinkedHashMap<>();
        Cursor c = (Cursor) queryMethod.invoke(
                provider, attr, uri, new String[] {"featurename", "parameters", "lists"}, null, null);
        if (c == null) {
            return out;
        }
        try {
            int iName = c.getColumnIndex("featurename");
            int iParam = c.getColumnIndex("parameters");
            int iLists = c.getColumnIndex("lists");
            while (c.moveToNext()) {
                String name = iName >= 0 && !c.isNull(iName) ? c.getString(iName) : null;
                if (name == null || name.isEmpty()) {
                    continue;
                }
                String param = iParam >= 0 && !c.isNull(iParam) ? c.getString(iParam) : null;
                String lists = iLists >= 0 && !c.isNull(iLists) ? c.getString(iLists) : null;
                out.put(name, new FeatureEntry(name, param, lists));
            }
        } finally {
            c.close();
        }
        return out;
    }

    private static Method findQueryMethod(Class<?> cls) throws NoSuchMethodException {
        Class<?> cancelCls;
        try {
            cancelCls = Class.forName("android.os.ICancellationSignal");
        } catch (ClassNotFoundException e) {
            throw new NoSuchMethodException("ICancellationSignal missing");
        }
        return cls.getMethod(
                "query",
                AttributionSource.class,
                Uri.class,
                String[].class,
                Bundle.class,
                cancelCls);
    }

    private static Method findBulkInsertMethod(Class<?> cls) {
        try {
            return cls.getMethod("bulkInsert", AttributionSource.class, Uri.class, ContentValues[].class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static void notifyUriChanged(Uri uri) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "content");
            if (b == null) {
                return;
            }
            Class<?> stub = Class.forName("android.content.IContentService$Stub");
            Object cs = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            int sdk = targetSdkVersion();
            for (Method m : cs.getClass().getMethods()) {
                if ("notifyChange".equals(m.getName())) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 7 && pt[0] == Uri[].class && pt[6] == String.class) {
                        m.invoke(cs, new Uri[] {uri}, null, Boolean.FALSE, Integer.valueOf(1),
                                Integer.valueOf(0), Integer.valueOf(sdk), "com.android.shell");
                        return;
                    }
                    if (pt.length == 6 && pt[0] == Uri[].class) {
                        m.invoke(cs, new Uri[] {uri}, null, Boolean.FALSE, Integer.valueOf(1),
                                Integer.valueOf(0), Integer.valueOf(sdk));
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
            if (ignored == null) {
                System.err.print("");
            }
        }
    }

    private static String detectRegion() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            String[] keys = {
                "persist.sys.oplus.region",
                "ro.oplus.pipeline.region",
                "ro.vendor.oplus.regionmark"
            };
            for (String k : keys) {
                String v = sanitizeRegion((String) get.invoke(null, k, ""));
                if (!v.isEmpty()) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
            if (ignored == null) {
                System.err.print("");
            }
        }
        return "";
    }

    private static String sanitizeRegion(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toUpperCase();
        if (s.length() < 2 || s.length() > 4) {
            return "";
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'A' || c > 'Z') {
                return "";
            }
        }
        return s;
    }

    private static String toJsonArray(List<String> items) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"');
            String s = items.get(i);
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                switch (c) {
                    case '"':  sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", Integer.valueOf(c)));
                        } else {
                            sb.append(c);
                        }
                }
            }
            sb.append('"');
        }
        sb.append(']');
        return sb.toString();
    }

    private static byte[] readAllBytes(File file) throws Exception {
        long len = file.length();
        if (len <= 0L || len > 8L * 1024L * 1024L) {
            return new byte[0];
        }
        byte[] buf = new byte[(int) len];
        FileInputStream fis = new FileInputStream(file);
        try {
            int pos = 0;
            while (pos < buf.length) {
                int n = fis.read(buf, pos, buf.length - pos);
                if (n < 0) {
                    break;
                }
                pos += n;
            }
            if (pos == buf.length) {
                return buf;
            }
            return Arrays.copyOf(buf, pos);
        } finally {
            fis.close();
        }
    }
}
