import android.os.IBinder;
import android.os.Parcel;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * OneOS (0.5.17): one key=value pair to AudioFlinger through the guest's own AudioSystem.setParameters, so the
 * binder call number is always this build's. guest_start.sh sent `service call media.audio_flinger 18`, which is
 * setParameters only in some builds (OxygenOS 16 on the A17: 20; a tester's module found it): there the Bluetooth
 * stream recovery and the call SIM slot did nothing. Run in the guest: app_process ... OneOSAudioParam "key=value".
 * Exits non-zero when the call could not be made, so the script can fall back.
 *
 * 0.5.33: `OneOSAudioParam --io 13,21 key=value` sends the pair to those output streams (AudioFlinger's
 * setParameters with an io handle), which AudioSystem.setParameters cannot: it always means io 0, the device.
 * Samsung's stream keys ("l_...") need it. The call number is read from this guest's own
 * audioflinger-aidl-cpp.so: the constant BpAudioFlingerService::setParameters moves into w1 right before its
 * transact (18 on One UI 8 on the A36). It is used only when getParameters' constant is the next number (the AIDL
 * order: setParameters, then getParameters), so a misread never calls another method; otherwise it exits 3.
 */
public final class OneOSAudioParam {
    // 0.5.40: up to three pairs joined by ';' in one call (Qualcomm's voice HAL reads "vsid=...;call_state=..." together).
    private static final String PAIR = "[A-Za-z0-9_.]{1,64}=[A-Za-z0-9_.,-]{0,64}";
    private static final String KV = PAIR + "(;" + PAIR + "){0,2}";
    private static final String SET = "_ZN7android5media21BpAudioFlingerService13setParametersEi";
    private static final String GET = "_ZN7android5media21BpAudioFlingerService13getParametersEi";
    private static final String VENDOR_EXT_SVC = "android.media.audio.IHalAdapterVendorExtension/default";
    private static final String VENDOR_EXT_DESC = "android.media.audio.IHalAdapterVendorExtension";
    private static final int TX_PARSE_VENDOR_PARAMETERS = 2; // IHalAdapterVendorExtension.aidl method #2
    private static final String MODULE_DEFAULT_SVC = "android.hardware.audio.core.IModule/default";
    private static final String MODULE_DESC = "android.hardware.audio.core.IModule";
    private static final String VENDOR_PARAM_DESC = "android.hardware.audio.core.VendorParameter";
    private static final String EXYNOS_ODM_ID = "odm-specific";
    private static final int TX_MODULE_SET_VENDOR_PARAMETERS = 34; // IModule.aidl V1..V4 frozen tx 34

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("--io") && args[1].matches("[0-9]{1,6}(,[0-9]{1,6}){0,15}") && args[2].matches(KV)) {
            System.exit(toStreams(args[1], args[2]));
        }
        if (args.length == 2 && args[0].equals("--module-vendor") && args[1].matches(KV)) {
            System.exit(toModuleVendor(args[1]));
        }
        if (args.length >= 2 && args.length <= 4 && args[0].equals("--exynos-module")) {
            boolean ok = true;
            for (int i = 1; i < args.length; i++) {
                if (!args[i].matches(KV)) { ok = false; break; }
            }
            if (ok) System.exit(toExynosModule(Arrays.copyOfRange(args, 1, args.length)));
        }
        if (args.length == 1 && args[0].equals("--reroute")) {
            System.exit(reroute());
        }
        if (args.length != 1 || !args[0].matches(KV)) {
            System.out.println("usage: OneOSAudioParam key=value[;key=value...] | OneOSAudioParam --io <io>[,<io>...] key=value | OneOSAudioParam --module-vendor key=value | OneOSAudioParam --exynos-module key=value [key=value...] | OneOSAudioParam --reroute");
            System.exit(2);
        }
        Class<?> as = Class.forName("android.media.AudioSystem");
        int r = (Integer) as.getMethod("setParameters", String.class).invoke(null, args[0]);
        System.out.println("AudioSystem.setParameters " + args[0] + ": " + r);
        System.exit(r == 0 ? 0 : 1);
    }

    /**
     * 0.5.57: media off Bluetooth A2DP for 300 ms and back (AudioSystem.setForceUse(FOR_MEDIA, FORCE_NO_BT_A2DP), then
     * FORCE_NONE), so the guest's audio policy makes its media patch to the A2DP device again. Samsung's Exynos HAL
     * decides whether A2DP is ready only when that route is requested: on the A56 (PixelOS a0fbc470) it was asked once,
     * "even though not ready", put the output in standby and skipped every write for the rest of the session, though
     * A2dpSuspended=false came a second later. FORCE_NONE is put back in every case.
     */
    private static int reroute() throws Exception {
        Class<?> as = Class.forName("android.media.AudioSystem");
        java.lang.reflect.Method force = as.getMethod("setForceUse", int.class, int.class);
        final int forMedia = 1, forceNoBtA2dp = 10, forceNone = 0;
        int off = -1, back = -1;
        try {
            off = (Integer) force.invoke(null, forMedia, forceNoBtA2dp);
            Thread.sleep(300);
        } finally {
            back = (Integer) force.invoke(null, forMedia, forceNone);
        }
        System.out.println("AudioSystem.setForceUse media: no A2DP " + off + ", back " + back);
        return back == 0 ? 0 : 1;
    }

    interface IntCursor {
        int pos();
        int size();
        int readInt();
        void seek(int pos);
    }

    /**
     * Scans one Stable AIDL VendorParameter[] array starting at cursor.pos(), advancing cursor to
     * its end, and returns the element count (0 if empty, -1 if null/truncated/malformed).
     * Each non-null Stable AIDL parcelable begins with an int32 byte size inclusive of those 4 bytes.
     */
    static int skipVendorParamArray(IntCursor c) {
        if (c.pos() + 4 > c.size()) return -1;
        int count = c.readInt();
        if (count < 0 || count > 1024) return -1;
        for (int i = 0; i < count; i++) {
            if (c.pos() + 4 > c.size()) return -1;
            int nonNull = c.readInt();
            if (nonNull == 0) continue;
            int pStart = c.pos();
            if (pStart + 4 > c.size()) return -1;
            int pSize = c.readInt();
            if (pSize < 4 || pStart + pSize > c.size()) return -1;
            c.seek(pStart + pSize);
        }
        return count;
    }

    /** Byte size of a Binder String16 on the wire (int32 charLen + UTF-16LE + NUL, padded to 4B). */
    static int wireString16Size(String s) {
        return 4 + (((s.length() + 1) * 2 + 3) & ~3);
    }

    /**
     * Builds the exact VendorParameter[] wire payload produced by Samsung Exynos
     * Audio_ParameterParser_exynos (verified byte-for-byte against Galaxy A56 s5e8855):
     *   VendorParameter[] {
     *     VendorParameter {
     *       id  = "odm-specific",
     *       ext = AParcelableHolder(VINTF=1) {
     *         "android.hardware.audio.core.VendorParameter",
     *         VendorParameter { id = kv, ext = empty AParcelableHolder(VINTF=1) }
     *       }
     *     }
     *   }
     */
    static byte[] buildExynosOdmArrayBytes(String kv) {
        int innerSize = 4 + wireString16Size(kv) + 12;
        int holderSize = wireString16Size(VENDOR_PARAM_DESC) + innerSize;
        int outerSize = 4 + wireString16Size(EXYNOS_ODM_ID) + 12 + holderSize;
        ByteBuffer b = ByteBuffer.allocate(8 + outerSize).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(1); // VendorParameter[] count = 1
        b.putInt(1); // elem 0 non-null
        b.putInt(outerSize);
        putWireString16(b, EXYNOS_ODM_ID);
        b.putInt(1); // outer ext non-null
        b.putInt(1); // AParcelableHolder stability = VINTF (1)
        b.putInt(holderSize);
        putWireString16(b, VENDOR_PARAM_DESC);
        b.putInt(innerSize);
        putWireString16(b, kv);
        b.putInt(1); // inner ext non-null
        b.putInt(1); // AParcelableHolder stability = VINTF (1)
        b.putInt(0); // inner ext empty holder size = 0
        return b.array();
    }

    private static void putWireString16(ByteBuffer b, String s) {
        b.putInt(s.length());
        for (int i = 0; i < s.length(); i++) {
            b.putShort((short) s.charAt(i));
        }
        b.putShort((short) 0);
        while ((b.position() & 3) != 0) b.put((byte) 0);
    }

    /**
     * Sends raw key=value pairs directly to Samsung Exynos android.hardware.audio.core.IModule/default
     * setVendorParameters (tx 34) wrapped in Exynos's odm-specific VendorParameter parcel.
     * Bypasses both AudioFlinger::filterReservedParameters() and any mismatched guest vendor extension.
     */
    private static int toExynosModule(String... kvs) throws Exception {
        java.lang.reflect.Method getSvc = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
        IBinder mod = (IBinder) getSvc.invoke(null, MODULE_DEFAULT_SVC);
        if (mod == null) {
            System.out.println(MODULE_DEFAULT_SVC + " not found");
            return 1;
        }
        int bad = 0;
        for (String kv : kvs) {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                int innerSize = 4 + wireString16Size(kv) + 12;
                int holderSize = wireString16Size(VENDOR_PARAM_DESC) + innerSize;
                int outerSize = 4 + wireString16Size(EXYNOS_ODM_ID) + 12 + holderSize;
                d.writeInterfaceToken(MODULE_DESC);
                d.writeInt(1); // VendorParameter[] count = 1
                d.writeInt(1); // elem 0 non-null
                d.writeInt(outerSize);
                d.writeString(EXYNOS_ODM_ID);
                d.writeInt(1); // outer ext non-null
                d.writeInt(1); // VINTF stability
                d.writeInt(holderSize);
                d.writeString(VENDOR_PARAM_DESC);
                d.writeInt(innerSize);
                d.writeString(kv);
                d.writeInt(1); // inner ext non-null
                d.writeInt(1); // VINTF stability
                d.writeInt(0); // inner ext size = 0
                d.writeInt(0); // async = false
                mod.transact(TX_MODULE_SET_VENDOR_PARAMETERS, d, r, 0);
                r.readException();
                System.out.println("IModule.setVendorParameters (exynos odm-specific) " + kv + ": ok");
            } catch (Exception e) {
                bad++;
                System.out.println("IModule.setVendorParameters (exynos odm-specific) " + kv + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                d.recycle();
                r.recycle();
            }
        }
        return bad == 0 ? 0 : 1;
    }

    /**
     * Parses raw key=value pairs through android.media.audio.IHalAdapterVendorExtension/default
     * (ParameterScope.MODULE) and sends the resulting VendorParameter[] directly to
     * android.hardware.audio.core.IModule/default::setVendorParameters (tx 34).
     * Supports both Android 17 ParameterScope parcelable ({scope, "default"}) and legacy Android 14-16 enum.
     */
    private static int toModuleVendor(String kv) throws Exception {
        java.lang.reflect.Method getSvc = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
        IBinder ext = (IBinder) getSvc.invoke(null, VENDOR_EXT_SVC);
        if (ext == null) {
            System.out.println(VENDOR_EXT_SVC + " not found");
            return 1;
        }
        IBinder mod = (IBinder) getSvc.invoke(null, MODULE_DEFAULT_SVC);
        if (mod == null) {
            System.out.println(MODULE_DEFAULT_SVC + " not found");
            return 1;
        }
        Parcel rep = Parcel.obtain();
        try {
            Exception lastErr = null;
            boolean parsed = false;
            for (int mode = 0; mode < 2 && !parsed; mode++) {
                Parcel req = Parcel.obtain();
                rep.setDataSize(0);
                rep.setDataPosition(0);
                try {
                    req.writeInterfaceToken(VENDOR_EXT_DESC);
                    if (mode == 0) {
                        // Android 17: parcelable ParameterScope { byte scope; String moduleName; }
                        int scopeSize = 4 + 4 + wireString16Size("default");
                        req.writeInt(1); // non-null
                        req.writeInt(scopeSize);
                        req.writeByte((byte) 0); // MODULE = 0
                        req.writeString("default");
                    } else {
                        // Android 14-16: enum ParameterScope { MODULE = 0, STREAM = 1 }
                        req.writeByte((byte) 0);
                    }
                    req.writeString(kv); // @utf8InCpp String (UTF-16 on Binder wire)
                    req.writeInt(0);     // out VendorParameter[] syncParameters (AParcel_resizeVector)
                    req.writeInt(0);     // out VendorParameter[] asyncParameters (AParcel_resizeVector)
                    ext.transact(TX_PARSE_VENDOR_PARAMETERS, req, rep, 0);
                    rep.readException();
                    parsed = true;
                } catch (Exception e) {
                    lastErr = e;
                } finally {
                    req.recycle();
                }
            }
            if (!parsed) throw lastErr != null ? lastErr : new RuntimeException("parseVendorParameters failed");
            IntCursor cur = new IntCursor() {
                public int pos() { return rep.dataPosition(); }
                public int size() { return rep.dataSize(); }
                public int readInt() { return rep.readInt(); }
                public void seek(int p) { rep.setDataPosition(p); }
            };
            int syncStart = rep.dataPosition();
            int syncCount = skipVendorParamArray(cur);
            int syncEnd = rep.dataPosition();
            if (syncCount < 0) {
                System.out.println("parseVendorParameters " + kv + ": malformed syncParameters (pos=" + syncStart + " size=" + rep.dataSize() + ")");
                return 1;
            }
            int asyncStart = rep.dataPosition();
            int asyncCount = skipVendorParamArray(cur);
            int asyncEnd = rep.dataPosition();
            if (asyncCount < 0) {
                System.out.println("parseVendorParameters " + kv + ": malformed asyncParameters (pos=" + asyncStart + " size=" + rep.dataSize() + ")");
                return 1;
            }
            if (syncCount == 0 && asyncCount == 0) {
                System.out.println("parseVendorParameters " + kv + ": parsed 0 params");
                return 1;
            }
            if (syncCount > 0) {
                sendModuleVendorSlice(mod, rep, syncStart, syncEnd - syncStart, false);
            }
            if (asyncCount > 0) {
                sendModuleVendorSlice(mod, rep, asyncStart, asyncEnd - asyncStart, true);
            }
            System.out.println("IModule.setVendorParameters " + kv + ": sync=" + syncCount + " async=" + asyncCount + " ok");
            return 0;
        } catch (Exception e) {
            System.out.println("IModule.setVendorParameters " + kv + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        } finally {
            rep.recycle();
        }
    }

    private static void sendModuleVendorSlice(IBinder mod, Parcel src, int offset, int len, boolean async) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(MODULE_DESC);
            d.appendFrom(src, offset, len);
            d.writeInt(async ? 1 : 0);
            mod.transact(TX_MODULE_SET_VENDOR_PARAMETERS, d, r, 0);
            r.readException();
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    static int sendToStreams(String ios, String kv) {
        try {
            return toStreams(ios, kv);
        } catch (Throwable t) {
            return 1;
        }
    }

    private static int toStreams(String ios, String kv) throws Exception {
        int code = -1;
        String from = null;
        for (String lib : new String[] {"/system/lib64/audioflinger-aidl-cpp.so", "/system/lib64/libaudioclient.so"}) {
            if (!new File(lib).isFile()) continue;
            int set = transactCode(lib, SET), get = transactCode(lib, GET);
            if (set > 0 && get == set + 1) { code = set; from = lib; break; }
            if (set > 0 || get > 0) System.out.println(lib + ": setParameters " + set + ", getParameters " + get + ": not used");
        }
        if (code < 0) {
            System.out.println("setParameters call number not found");
            return 3;
        }
        IBinder af = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
            .invoke(null, "media.audio_flinger");
        if (af == null) {
            System.out.println("media.audio_flinger not found");
            return 1;
        }
        int bad = 0;
        StringBuilder out = new StringBuilder("setParameters (" + code + ", " + new File(from).getName() + ") " + kv + ":");
        for (String s : ios.split(",")) {
            int io = Integer.parseInt(s);
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken("android.media.IAudioFlingerService");
                d.writeInt(io);
                d.writeString(kv);
                af.transact(code, d, r, 0);
                r.readException();
                out.append(" io ").append(io).append(" ok");
            } catch (Exception e) {
                bad++;
                out.append(" io ").append(io).append(" ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
            } finally {
                d.recycle();
                r.recycle();
            }
        }
        System.out.println(out);
        return bad == 0 ? 0 : 1;
    }

    /** The w1 constant right before the first indirect call in the named function of an arm64 ELF, or -1. */
    static int transactCode(String path, String prefix) {
        try (RandomAccessFile f = new RandomAccessFile(path, "r")) {
            if (f.length() > 64L << 20) return -1;
            byte[] all = new byte[(int) f.length()];
            f.readFully(all);
            ByteBuffer b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt(0) != 0x464c457f || all[4] != 2 || b.getShort(0x12) != 183) return -1; // ELF64, AArch64
            long shoff = b.getLong(0x28);
            int shentsize = b.getShort(0x3a) & 0xffff, shnum = b.getShort(0x3c) & 0xffff;
            long phoff = b.getLong(0x20);
            int phentsize = b.getShort(0x36) & 0xffff, phnum = b.getShort(0x38) & 0xffff;
            for (int i = 0; i < shnum; i++) {
                int sh = (int) (shoff + (long) i * shentsize);
                if (b.getInt(sh + 4) != 11) continue; // SHT_DYNSYM
                long symoff = b.getLong(sh + 0x18), symsize = b.getLong(sh + 0x20), ent = b.getLong(sh + 0x38);
                int strsh = (int) (shoff + (long) b.getInt(sh + 0x28) * shentsize);
                long stroff = b.getLong(strsh + 0x18);
                byte[] want = prefix.getBytes(StandardCharsets.US_ASCII);
                for (long s = symoff; s + 24 <= symoff + symsize; s += ent) {
                    int name = (int) (stroff + (b.getInt((int) s) & 0xffffffffL));
                    long value = b.getLong((int) s + 8), size = b.getLong((int) s + 16);
                    if (value == 0 || !startsWith(all, name, want)) continue;
                    long off = -1;
                    for (int p = 0; p < phnum; p++) {
                        int ph = (int) (phoff + (long) p * phentsize);
                        if (b.getInt(ph) != 1) continue; // PT_LOAD
                        long po = b.getLong(ph + 8), pv = b.getLong(ph + 0x10), pf = b.getLong(ph + 0x20);
                        if (value >= pv && value < pv + pf) off = po + (value - pv);
                    }
                    if (off < 0) return -1;
                    long end = off + Math.min(size > 0 ? size : 0x800, 0x800);
                    int movAt = -100, imm = -1, n = 0;
                    for (long a = off; a + 4 <= end && a + 4 <= all.length; a += 4, n++) {
                        int insn = b.getInt((int) a);
                        if ((insn & 0xffe0001f) == 0x52800001) { movAt = n; imm = (insn >>> 5) & 0xffff; } // movz w1, #imm
                        boolean blr = (insn & 0xfffffc1f) == 0xd63f0000 || (insn & 0xfefff800) == 0xd63f0800; // blr / blraa(z)
                        if (blr && n - movAt <= 3 && imm > 0 && imm < 1000) return imm;
                    }
                    return -1;
                }
            }
        } catch (Exception e) {
            return -1;
        }
        return -1;
    }

    private static boolean startsWith(byte[] all, int at, byte[] want) {
        if (at < 0 || at + want.length > all.length) return false;
        for (int i = 0; i < want.length; i++) if (all[at + i] != want[i]) return false;
        return true;
    }
}
