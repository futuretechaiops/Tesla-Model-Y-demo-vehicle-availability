package com.modelywatch.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Durable local history (SQLite) of checks and the cars they saw. Powers the
 * in-app sortable history. The fast dedup path stays in Prefs; this is the
 * long-term record the user can browse. No cloud, no account.
 */
public class Db extends SQLiteOpenHelper {
    private static final String NAME = "modelywatch.db";
    private static final int VERSION = 1;

    public Db(Context c) { super(c, NAME, null, VERSION); }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE runs("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL, postcode TEXT NOT NULL, source TEXT NOT NULL,"
                + "fresh INTEGER, review INTEGER, notavail INTEGER, errors INTEGER, cached INTEGER,"
                + "note TEXT)");
        db.execSQL("CREATE TABLE cars("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "run_id INTEGER NOT NULL, ts INTEGER NOT NULL, postcode TEXT NOT NULL,"
                + "car_key TEXT, vin_tail TEXT, plate TEXT, reg_date TEXT, trim TEXT,"
                + "price INTEGER, demo INTEGER, miles INTEGER, state TEXT, pickup TEXT)");
        db.execSQL("CREATE INDEX idx_cars_ts ON cars(ts)");
        db.execSQL("CREATE INDEX idx_cars_key ON cars(car_key)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {}

    /** Records one completed check and every car row it produced. */
    public static synchronized void recordRun(Context c, String source, String postcode,
            int review, int notavail, int errors, int cached, String note, JSONArray carRows) {
        SQLiteDatabase db = new Db(c).getWritableDatabase();
        try {
            long now = System.currentTimeMillis();
            ContentValues r = new ContentValues();
            r.put("ts", now);
            r.put("postcode", postcode);
            r.put("source", source);
            r.put("fresh", review + notavail + errors);
            r.put("review", review);
            r.put("notavail", notavail);
            r.put("errors", errors);
            r.put("cached", cached);
            r.put("note", note == null ? "" : note);
            long runId = db.insert("runs", null, r);
            if (carRows != null) {
                for (int i = 0; i < carRows.length(); i++) {
                    JSONObject car = carRows.optJSONObject(i);
                    if (car == null) continue;
                    ContentValues v = new ContentValues();
                    v.put("run_id", runId);
                    v.put("ts", now);
                    v.put("postcode", postcode);
                    v.put("car_key", car.optString("carId"));
                    v.put("vin_tail", car.optString("vinTail"));
                    v.put("plate", car.optString("plate"));
                    v.put("reg_date", car.optString("regDate"));
                    v.put("trim", car.optString("trim"));
                    v.put("price", car.optLong("price"));
                    v.put("demo", car.optBoolean("demo") ? 1 : 0);
                    v.put("miles", car.optLong("miles"));
                    v.put("state", car.optString("state"));
                    v.put("pickup", car.optString("pickup"));
                    db.insert("cars", null, v);
                }
            }
        } finally {
            db.close();
        }
    }

    /** Most recent record per car, sorted as requested: "ts" (default), "price", "state". */
    public static synchronized JSONArray latestCars(Context c, String sort) {
        String order;
        if ("price".equals(sort)) order = "c.price ASC";
        else if ("state".equals(sort)) order = "c.state ASC, c.ts DESC";
        else order = "c.ts DESC";
        JSONArray out = new JSONArray();
        SQLiteDatabase db = new Db(c).getReadableDatabase();
        try {
            try (Cursor cur = db.rawQuery(
                    "SELECT c.* FROM cars c JOIN (SELECT car_key, MAX(ts) AS mts FROM cars GROUP BY car_key) l"
                    + " ON c.car_key = l.car_key AND c.ts = l.mts ORDER BY " + order + " LIMIT 300", null)) {
                while (cur.moveToNext()) {
                    JSONObject o = new JSONObject();
                    o.put("carKey", cur.getString(cur.getColumnIndexOrThrow("car_key")));
                    o.put("vinTail", cur.getString(cur.getColumnIndexOrThrow("vin_tail")));
                    o.put("plate", cur.getString(cur.getColumnIndexOrThrow("plate")));
                    o.put("regDate", cur.getString(cur.getColumnIndexOrThrow("reg_date")));
                    o.put("trim", cur.getString(cur.getColumnIndexOrThrow("trim")));
                    o.put("price", cur.getLong(cur.getColumnIndexOrThrow("price")));
                    o.put("demo", cur.getInt(cur.getColumnIndexOrThrow("demo")) == 1);
                    o.put("miles", cur.getLong(cur.getColumnIndexOrThrow("miles")));
                    o.put("state", cur.getString(cur.getColumnIndexOrThrow("state")));
                    o.put("ts", cur.getLong(cur.getColumnIndexOrThrow("ts")));
                    o.put("postcode", cur.getString(cur.getColumnIndexOrThrow("postcode")));
                    out.put(o);
                }
            }
        } catch (Exception ignored) {
        } finally {
            db.close();
        }
        return out;
    }

    /** Recent check runs, newest first. */
    public static synchronized JSONArray recentRuns(Context c) {
        JSONArray out = new JSONArray();
        SQLiteDatabase db = new Db(c).getReadableDatabase();
        try {
            try (Cursor cur = db.rawQuery(
                    "SELECT * FROM runs ORDER BY ts DESC LIMIT 50", null)) {
                while (cur.moveToNext()) {
                    JSONObject o = new JSONObject();
                    o.put("ts", cur.getLong(cur.getColumnIndexOrThrow("ts")));
                    o.put("postcode", cur.getString(cur.getColumnIndexOrThrow("postcode")));
                    o.put("source", cur.getString(cur.getColumnIndexOrThrow("source")));
                    o.put("fresh", cur.getInt(cur.getColumnIndexOrThrow("fresh")));
                    o.put("review", cur.getInt(cur.getColumnIndexOrThrow("review")));
                    o.put("notavail", cur.getInt(cur.getColumnIndexOrThrow("notavail")));
                    o.put("errors", cur.getInt(cur.getColumnIndexOrThrow("errors")));
                    o.put("cached", cur.getInt(cur.getColumnIndexOrThrow("cached")));
                    out.put(o);
                }
            }
        } catch (Exception ignored) {
        } finally {
            db.close();
        }
        return out;
    }
}
