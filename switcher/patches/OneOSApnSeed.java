import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * OneOS: One UI's APNs for the guest's SIM, before the guest boots (guest_prepare.sh, section 5c2).
 *
 * HyperOS 4 Global on the S26 Ultra with a Rogers SIM (2026-12-07): the guest's APN list (from its own
 * apns-conf.xml) is old. It has no "mobile.apn", the APN One UI attaches with, and its preferred APN for the SIM was
 * "internet.com". The guest sent that as the LTE attach APN, the modem re-attached, the network rejected it (EMM
 * causes 15 and 13), the phone fell to 2G without data, Samsung's IMS never registered VoLTE, and incoming calls
 * never arrived. The prefs-only seeding of section 5c2 could not help: it looks the APN up by name in the guest's
 * table (no such row) and took the guest's sub id as slot + 1 (the guest's siminfo had slot 1 as sub 1).
 *
 * With One UI's rows copied in (Rogers Internet mobile.apn, IMS ims IPV6, netsvcs xcap/epdg, data.apn) and the
 * preferred APN pointed at mobile.apn, the same session attached on LTE without a reject, both data calls came up
 * with addresses and VoLTE registered a second later.
 *
 * Usage (as root, through app_process, in One UI before the switch):
 *   OneOSApnSeed <guest telephony.db> <One UI telephony.db> <slot> <mcc> <mnc> <apn>
 * Nothing is specific to one carrier: mcc, mnc and the APN name are One UI's own for that SIM at the switch.
 * Copies every row of One UI's carriers table for that mcc/mnc without an MVNO match (the network operator's own
 * APNs), plus the rows of the preferred APN itself even if they carry one (an MVNO user), that the guest's table does not already have with the same apn, type and protocol; a guest row of the same
 * apn and type with another protocol is turned off (carrier_enabled 0), so the data stack takes One UI's. Then prints
 * one line "sub=<guest sub id> apn_id=<guest row id of <apn> with a default type>" for the caller to write into the
 * guest's preferred-apn prefs, or "error=<reason>". Only the columns both tables have are copied; nothing of One UI's
 * database is written (it is opened read-only).
 */
public final class OneOSApnSeed {
    private OneOSApnSeed() {
    }

    public static void main(String[] args) {
        try {
            System.out.println(run(args));
        } catch (Throwable t) {
            System.out.println("error=" + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    static String run(String[] a) {
        if (a.length != 6) {
            return "error=usage";
        }
        String guestDb = a[0], hostDb = a[1], slot = a[2], mcc = a[3], mnc = a[4], apn = a[5];
        String numeric = mcc + mnc;
        SQLiteDatabase host = SQLiteDatabase.openDatabase(hostDb, null, SQLiteDatabase.OPEN_READONLY);
        SQLiteDatabase guest = SQLiteDatabase.openDatabase(guestDb, null, SQLiteDatabase.OPEN_READWRITE);
        try {
            String sub = null;
            try (Cursor c = guest.rawQuery("select _id from siminfo where sim_id=? order by _id desc limit 1",
                    new String[] {slot})) {
                if (c.moveToFirst()) {
                    sub = c.getString(0);
                }
            }
            if (sub == null) {
                return "error=no siminfo row for slot " + slot;
            }
            Set<String> guestCols = columns(guest, "carriers");
            List<String> common = new ArrayList<>();
            for (String col : columns(host, "carriers")) {
                if (!col.equals("_id") && guestCols.contains(col)) {
                    common.add(col);
                }
            }
            if (!common.contains("apn") || !common.contains("type") || !common.contains("numeric")
                    || !common.contains("protocol")) {
                return "error=carriers tables without apn/type/numeric/protocol";
            }
            int added = 0, disabled = 0;
            guest.beginTransaction();
            try {
                // The operator's own rows, and the preferred APN's row even when it is an MVNO's (a sub-brand on the
                // operator's network: its APN row carries an MVNO match, and it is the one One UI attaches with).
                String where = "numeric=? and ((mvno_type is null or mvno_type='') or apn=?)";
                try (Cursor c = host.query("carriers", common.toArray(new String[0]), where, new String[] {numeric, apn},
                        null, null, "_id")) {
                    while (c.moveToNext()) {
                        ContentValues v = new ContentValues();
                        for (int i = 0; i < common.size(); i++) {
                            String col = common.get(i);
                            switch (c.getType(i)) {
                                case Cursor.FIELD_TYPE_NULL: v.putNull(col); break;
                                case Cursor.FIELD_TYPE_INTEGER: v.put(col, c.getLong(i)); break;
                                case Cursor.FIELD_TYPE_FLOAT: v.put(col, c.getDouble(i)); break;
                                case Cursor.FIELD_TYPE_BLOB: v.put(col, c.getBlob(i)); break;
                                default: v.put(col, c.getString(i));
                            }
                        }
                        String rApn = v.getAsString("apn"), rType = v.getAsString("type"), rProto = v.getAsString("protocol");
                        if (exists(guest, numeric, rApn, rType, rProto)) {
                            continue;
                        }
                        ContentValues off = new ContentValues();
                        off.put("carrier_enabled", 0);
                        disabled += guest.update("carriers", off,
                                "numeric=? and apn=? and type=? and protocol<>? and carrier_enabled<>0",
                                new String[] {numeric, rApn, rType, rProto});
                        if (guest.insertWithOnConflict("carriers", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1) {
                            added++;
                        }
                    }
                }
                guest.setTransactionSuccessful();
            } finally {
                guest.endTransaction();
            }
            String id = null;
            try (Cursor c = guest.rawQuery("select _id from carriers where numeric=? and apn=? and type like 'default%'"
                    + " and carrier_enabled<>0 order by _id desc limit 1", new String[] {numeric, apn})) {
                if (c.moveToFirst()) {
                    id = c.getString(0);
                }
            }
            if (id == null) {
                return "error=no guest row for " + apn + " (added " + added + ")";
            }
            return "sub=" + sub + " apn_id=" + id + " added=" + added + " disabled=" + disabled;
        } finally {
            guest.close();
            host.close();
        }
    }

    private static boolean exists(SQLiteDatabase db, String numeric, String apn, String type, String proto) {
        try (Cursor c = db.rawQuery("select 1 from carriers where numeric=? and apn=? and type=? and protocol=?"
                + " and carrier_enabled<>0 limit 1", new String[] {numeric, apn, type, proto})) {
            return c.moveToFirst();
        }
    }

    private static Set<String> columns(SQLiteDatabase db, String table) {
        Set<String> out = new HashSet<>();
        try (Cursor c = db.rawQuery("pragma table_info(" + table + ")", null)) {
            while (c.moveToNext()) {
                out.add(c.getString(1));
            }
        }
        return out;
    }
}
