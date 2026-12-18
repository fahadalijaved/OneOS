import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * One UI's CSC feature file (cscfeature.xml, /optics/configs/carriers/.../conf/system) with chosen features set.
 *
 *   CLASSPATH=OneOSCsc.dex app_process /system/bin OneOSCsc &lt;in&gt; &lt;out&gt; CscFeature_X=value ...
 *
 * Samsung stores the file gzip'd and scrambled (com.samsung.android.feature.TextDecoder: every byte rotated left by
 * SHIFTS[i % 256] and xor'd with SALTS[i % 256]; the tables are TextDecoder's own, the same in One UI 8 to 9.5). The
 * file is decoded (a plain file is read as it is), each feature's value replaced or the feature added before
 * &lt;/FeatureSet&gt;, and written back the way it came. Prints one line per feature: "set", "added" or "kept"
 * (already that value). Exit 1 without a FeatureSet or on any error; the output is then not written.
 */
public final class OneOSCsc {
    private static final byte[] SALTS = hex("41c521de6b1c95374e11af06b087dde9487ac1d54477b291c41f3c395ca89cbb965b455d6e175d35d4cd40b02e02fc0cd350d4dd91e4be8c2702e5d3cc7d2742a63f97bd54c7fcfc65a6510adf0143c7b912b66660a740ef36a2acbe0e777902b2b1593f5d6db2cd42dc205603c6f15c3a02a7b0f3ff7afc303fd43b64d6d33bf9efca22ca47c0e6a9b0efd4da90460a965fe8fc8a2dabf355199a890ddb742ebb3b2aa6da976589dc61fdc2a59f83110e6ab889636f1412e57140e84ac49c1a38d4ba0ccd9ce0f51a308b62a333e7b1e1615797c007f39b2186059859d48b3fb0fab992e397746ba35bd7f3148db22b4f860666e0348acd489829da7c4882dd");
    private static final byte[] SHIFTS = hex("01010002020405000407010605030301020500060202040202030002010204030400000003050301060506010101000003020707050607030501000706030605040503050103030105040100000206060606040001010005050402040601070102010106050407060501060700020603010701010704000402050301010506000305030605070205060602020306000403020002020305030302050505010301010104050106020407010406000604030206010603020106070302010105060702020207040607050301040207010602040105060504050001010603070200020500010303020607070205060004010205030706050205020001030104030402");

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static byte[] unscramble(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            int s = SHIFTS[i & 0xff] & 7, x = in[i] & 0xff;
            out[i] = (byte) ((((x << s) | (x >>> (8 - s))) & 0xff) ^ (SALTS[i & 0xff] & 0xff));
        }
        return out;
    }

    static byte[] scramble(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            int s = SHIFTS[i & 0xff] & 7, y = (in[i] ^ SALTS[i & 0xff]) & 0xff;
            out[i] = (byte) (((y >>> s) | (y << (8 - s))) & 0xff);
        }
        return out;
    }

    static byte[] gunzip(byte[] in) throws Exception {
        try (InputStream z = new GZIPInputStream(new ByteArrayInputStream(in))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = z.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    static byte[] gzip(byte[] in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(o)) { z.write(in); }
        return o.toByteArray();
    }

    static String escape(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static void main(String[] args) {
        try {
            if (args.length < 3) throw new IllegalArgumentException("usage: OneOSCsc <in> <out> CscFeature_X=value ...");
            byte[] raw = Files.readAllBytes(new File(args[0]).toPath());
            boolean scrambled;
            String xml;
            try {
                xml = new String(gunzip(unscramble(raw)), StandardCharsets.UTF_8);
                scrambled = true;
            } catch (Exception notScrambled) {
                xml = new String(raw, StandardCharsets.UTF_8);
                scrambled = false;
            }
            if (!xml.contains("</FeatureSet>")) throw new IllegalStateException(args[0] + ": no FeatureSet");
            StringBuilder add = new StringBuilder();
            for (int a = 2; a < args.length; a++) {
                int eq = args[a].indexOf('=');
                String k = eq > 0 ? args[a].substring(0, eq) : "";
                if (!k.matches("CscFeature_[A-Za-z0-9_]+")) throw new IllegalArgumentException("bad feature: " + args[a]);
                String v = escape(args[a].substring(eq + 1)), open = "<" + k + ">", close = "</" + k + ">";
                int s = xml.indexOf(open), e = s < 0 ? -1 : xml.indexOf(close, s);
                if (s >= 0 && e > s) {
                    if (xml.substring(s + open.length(), e).equals(v)) { System.out.println("kept " + k); continue; }
                    xml = xml.substring(0, s + open.length()) + v + xml.substring(e);
                    System.out.println("set " + k);
                } else {
                    add.append("    ").append(open).append(v).append(close).append('\n');
                    System.out.println("added " + k);
                }
            }
            if (add.length() > 0) {
                int f = xml.lastIndexOf("</FeatureSet>"), ls = xml.lastIndexOf('\n', f) + 1;
                xml = xml.substring(0, ls) + add + xml.substring(ls);
            }
            byte[] text = xml.getBytes(StandardCharsets.UTF_8);
            byte[] out = scrambled ? scramble(gzip(text)) : text;
            if (scrambled && !new String(gunzip(unscramble(out)), StandardCharsets.UTF_8).equals(xml))
                throw new IllegalStateException("round trip failed");
            File tmp = new File(args[1] + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(out); }
            if (!tmp.renameTo(new File(args[1]))) throw new IllegalStateException("cannot write " + args[1]);
            System.out.println(scrambled ? "scrambled" : "plain");
        } catch (Exception e) {
            System.err.println("OneOSCsc: " + e);
            System.exit(1);
        }
    }
}
