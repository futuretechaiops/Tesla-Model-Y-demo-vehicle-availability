package com.modelywatch.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

public class Prefs {
    private static final String PREFS = "modelywatch";
    private static final String KEY_POSTCODE = "postcode";
    private static final String KEY_AUTO_PAUSED = "auto_paused";
    private static final String KEY_PAUSE_REASON = "auto_pause_reason";
    private static final String KEY_LAST_AUTO = "last_auto";
    private static final String KEY_AUTO_STARTS = "auto_starts";
    private static final long DAY_MS = 24L * 3600 * 1000;
    public static final int MAX_AUTO_PER_DAY = 3;
    public static final String DEFAULT_POSTCODE = "RG24 9RE";

    private static final String KEY_CAR_CACHE = "car_cache";
    private static final long CAR_TTL_MS = 12L * 3600 * 1000; // remembered results expire after 12h
    private static final int CAR_CACHE_MAX = 200;

    /** A remembered per-car result. Never treated as fresh: the UI shows its age. */
    public static class CachedCar {
        public final String state; public final String pickup; public final long when;
        CachedCar(String state, String pickup, long when) {
            this.state = state; this.pickup = pickup; this.when = when;
        }
    }

    private static JSONObject cacheJson(SharedPreferences p) {
        return cacheJson(p, KEY_CAR_CACHE);
    }

    /** Returns a remembered result only if same postcode and younger than the TTL. */
    public static synchronized CachedCar getCachedCar(Context c, String vin, String postcode) {
        SharedPreferences p = prefs(c);
        JSONObject all = cacheJson(p);
        JSONObject e = all.optJSONObject(vin);
        if (e == null) return null;
        if (!postcode.equals(e.optString("pc"))) return null; // postcode isolation
        long when = e.optLong("when", 0);
        if (System.currentTimeMillis() - when > CAR_TTL_MS) {
            all.remove(vin);
            p.edit().putString(KEY_CAR_CACHE, all.toString()).apply();
            return null; // expired: stale eligibility is never shown as current
        }
        return new CachedCar(e.optString("state"), e.optString("pickup"), when);
    }

    // ---- "seen" store: which cars the user has already been shown, for
    // change-only notifications. Longer-lived than the result cache. ----
    private static final String KEY_SEEN = "seen_cars";
    private static final int SEEN_MAX = 500;

    /** Last shown state for a car id under this postcode, or null if never shown. */
    public static synchronized String getSeenState(Context c, String id, String postcode) {
        JSONObject e = cacheJson(prefs(c), KEY_SEEN).optJSONObject(id);
        if (e == null || !postcode.equals(e.optString("pc"))) return null;
        String st = e.optString("state", "");
        return st.isEmpty() ? null : st;
    }

    /** Records the states shown by a completed check. Merges; never wipes on failure. */
    public static synchronized void markSeen(Context c, Map<String, String> idToState, String postcode) {
        if (idToState == null || idToState.isEmpty()) return;
        SharedPreferences p = prefs(c);
        JSONObject all = cacheJson(p, KEY_SEEN);
        try {
            long now = System.currentTimeMillis();
            for (Map.Entry<String, String> en : idToState.entrySet()) {
                JSONObject e = new JSONObject();
                e.put("state", en.getValue()); e.put("pc", postcode); e.put("when", now);
                all.put(en.getKey(), e);
            }
            while (all.length() > SEEN_MAX) {
                String oldest = null; long oldestWhen = Long.MAX_VALUE;
                Iterator<String> it = all.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject e = all.optJSONObject(k);
                    long w = e == null ? 0 : e.optLong("when", 0);
                    if (w < oldestWhen) { oldestWhen = w; oldest = k; }
                }
                if (oldest == null) break;
                all.remove(oldest);
            }
            p.edit().putString(KEY_SEEN, all.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static JSONObject cacheJson(SharedPreferences p, String key) {
        try { return new JSONObject(p.getString(key, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    /** Remembers a verified result (errors are never cached). Evicts oldest past the cap. */
    public static synchronized void putCachedCar(Context c, String vin, String postcode,
                                                 String state, String pickup) {
        if (vin == null || vin.isEmpty()) return;
        if (!"no".equals(state) && !"review".equals(state)) return;
        SharedPreferences p = prefs(c);
        JSONObject all = cacheJson(p);
        try {
            JSONObject e = new JSONObject();
            e.put("state", state); e.put("pickup", pickup); e.put("pc", postcode);
            e.put("when", System.currentTimeMillis());
            all.put(vin, e);
            while (all.length() > CAR_CACHE_MAX) {
                String oldest = null; long oldestWhen = Long.MAX_VALUE;
                Iterator<String> it = all.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    long w = all.optJSONObject(k) == null ? 0 : all.optJSONObject(k).optLong("when", 0);
                    if (w < oldestWhen) { oldestWhen = w; oldest = k; }
                }
                if (oldest == null) break;
                all.remove(oldest);
            }
            p.edit().putString(KEY_CAR_CACHE, all.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, 0);
    }

    public static boolean isAutoPaused(Context c) {
        return prefs(c).getBoolean(KEY_AUTO_PAUSED, false);
    }

    public static void setAutoPaused(Context c, boolean paused, String reason) {
        prefs(c).edit().putBoolean(KEY_AUTO_PAUSED, paused)
                .putString(KEY_PAUSE_REASON, paused ? reason : "").apply();
    }

    public static String getPauseReason(Context c) {
        return prefs(c).getString(KEY_PAUSE_REASON, "");
    }

    public static void setLastAuto(Context c, String s) {
        prefs(c).edit().putString(KEY_LAST_AUTO, s).apply();
    }

    public static String getLastAuto(Context c) {
        return prefs(c).getString(KEY_LAST_AUTO, "No automatic check has run yet");
    }

    /**
     * Rolling-24h cap on automatic check starts. Returns true and records the
     * start when fewer than MAX_AUTO_PER_DAY starts happened in the last 24h.
     * WorkManager timing alone cannot guarantee the cap (periodic work can run
     * early), so this is enforced here. Manual checks are not counted.
     */
    public static synchronized boolean recordAutoStart(Context c) {
        long now = System.currentTimeMillis();
        long cutoff = now - DAY_MS;
        String raw = prefs(c).getString(KEY_AUTO_STARTS, "");
        StringBuilder keep = new StringBuilder();
        int count = 0;
        for (String t : raw.split(",")) {
            t = t.trim();
            if (t.isEmpty()) continue;
            try {
                long ts = Long.parseLong(t);
                if (ts > cutoff) { keep.append(ts).append(','); count++; }
            } catch (NumberFormatException ignored) {}
        }
        if (count >= MAX_AUTO_PER_DAY) {
            prefs(c).edit().putString(KEY_AUTO_STARTS, keep.toString()).apply();
            return false;
        }
        keep.append(now);
        prefs(c).edit().putString(KEY_AUTO_STARTS, keep.toString()).apply();
        return true;
    }

    public static String getPostcode(Context c) {
        return c.getSharedPreferences(PREFS, 0).getString(KEY_POSTCODE, DEFAULT_POSTCODE);
    }

    public static boolean setPostcode(Context c, String pc) {
        String norm = pc == null ? "" : pc.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (!norm.matches("^[A-Z]{1,2}[0-9][A-Z0-9]? ?[0-9][A-Z]{2}$")) return false;
        c.getSharedPreferences(PREFS, 0).edit().putString(KEY_POSTCODE, norm).apply();
        return true;
    }
}
