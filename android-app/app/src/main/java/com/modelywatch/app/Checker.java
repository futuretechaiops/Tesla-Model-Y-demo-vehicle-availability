package com.modelywatch.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Blocking inventory checker. Call run() from a background thread.
 * Conservative by design: no "available" verdict - rendered non-negative
 * content is always reported as "review".
 */
public class Checker {

    public interface Callback {
        void onStatus(String msg);
        void onCar(JSONObject row);
        void onDone(int review, int notAvailable, int errors, String postcode, boolean truncated, int cached);
        void onError(String msg);
        void onBlocked(String msg);
        void onAborted(int done, int total);
    }

    public static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    /** Set by requestStop(); checked between cars and inside polling loops. */
    public static final AtomicBoolean STOP = new AtomicBoolean(false);

    /** Ask any running check to abort at its next checkpoint. */
    public static void requestStop() { STOP.set(true); }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    private static final String MODEL = "my";
    private static final String NO_PICKUP = "not available for your registration postal code";
    private static final int PER_CAR_TIMEOUT_MS = 45000;

    private final Context ctx;
    private final WebView provided;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView scraper;
    private final AtomicReference<CountDownLatch> latchRef = new AtomicReference<>();

    public Checker(Context ctx, WebView providedScraper) {
        this.ctx = ctx;
        this.provided = providedScraper;
    }

    private final WebViewClient client = new WebViewClient() {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            // Only Tesla pages may load here; block everything else.
            return url == null || !url.startsWith("https://www.tesla.com/");
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CountDownLatch l = latchRef.get();
            if (l != null) l.countDown();
        }
    };

    private void initWebView() throws Exception {
        if (provided != null) { scraper = provided; return; }
        CountDownLatch l = new CountDownLatch(1);
        handler.post(() -> {
            // No JavascriptInterface: this WebView loads remote pages.
            scraper = new WebView(ctx);
            scraper.getSettings().setJavaScriptEnabled(true);
            scraper.getSettings().setDomStorageEnabled(true);
            scraper.setWebViewClient(client);
            l.countDown();
        });
        l.await(15, TimeUnit.SECONDS);
        if (scraper == null) throw new IllegalStateException("WebView init failed");
    }

    private String evalScraper(String code, long timeoutMs) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        AtomicReference<String> out = new AtomicReference<>();
        handler.post(() -> scraper.evaluateJavascript(code, v -> {
            out.set(v);
            l.countDown();
        }));
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !STOP.get()) {
            if (l.await(200, TimeUnit.MILLISECONDS)) break;
        }
        String v = out.get();
        if (v == null || v.equals("null")) return null;
        try {
            return new JSONArray("[" + v + "]").getString(0);
        } catch (Exception e) {
            return v;
        }
    }

    private void loadScraper(String url, long timeoutMs) {
        CountDownLatch l = new CountDownLatch(1);
        latchRef.set(l);
        handler.post(() -> scraper.loadUrl(url));
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !STOP.get()) {
            try {
                if (l.await(200, TimeUnit.MILLISECONDS)) break;
            } catch (InterruptedException ignored) {}
        }
        latchRef.set(null);
    }

    /** Same-origin fetch inside the loaded Tesla page; returns "status\nbody".
        No JS bridge: the page's own promise stores the result and we poll it. */
    private String fetchViaPage(String path) throws Exception {
        evalScraper("window.__fr=null;fetch(" + JSONObject.quote(path) + ",{credentials:'include'})"
                + ".then(r=>r.text().then(t=>{window.__fr=r.status+'\\n'+t}))"
                + ".catch(e=>{window.__fr='ERR\\n'+e});'started'", 10000);
        long deadline = System.currentTimeMillis() + PER_CAR_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline && !STOP.get()) {
            Thread.sleep(500);
            String v = evalScraper("window.__fr", 10000);
            if (v != null) return v;
        }
        return null;
    }

    private void haltScraper() {
        handler.post(() -> { if (scraper != null) scraper.stopLoading(); });
    }

    /** Runs the full check. Blocks the calling thread; call from a background thread. */
    public void run(String postcode, int maxCars, Callback cb) {
        STOP.set(false);
        try {
            initWebView();
            cb.onStatus("Opening Tesla inventory page...");
            loadScraper("https://www.tesla.com/en_GB/inventory/new/" + MODEL
                    + "?arrangeby=plh&zip=" + URLEncoder.encode(postcode, "UTF-8")
                    + "&PaymentType=cash", 60000);
            Thread.sleep(5000);

            JSONObject q = new JSONObject();
            q.put("model", MODEL); q.put("condition", "new"); q.put("options", new JSONObject());
            q.put("arrangeby", "Price"); q.put("order", "asc"); q.put("market", "GB");
            q.put("language", "en"); q.put("super_region", "europe");
            q.put("lng", -1.1); q.put("lat", 51.26); q.put("zip", postcode);
            q.put("range", 0); q.put("region", "GB");
            JSONObject query = new JSONObject();
            query.put("query", q); query.put("offset", 0); query.put("count", 50);
            query.put("outsideOffset", 0); query.put("outsideSearch", false);
            query.put("isFalconDeliverySelectionEnabled", true); query.put("version", "v2");

            cb.onStatus("Fetching inventory list...");
            String raw = fetchViaPage("/inventory/api/v4/inventory-results?query="
                    + URLEncoder.encode(query.toString(), "UTF-8"));
            if (raw == null) {
                if (STOP.get()) { cb.onAborted(0, 0); haltScraper(); return; }
                cb.onError("Inventory request failed: no response");
                return;
            }
            int nl = raw.indexOf('\n');
            int status = Integer.parseInt(raw.substring(0, nl).trim());
            String body = raw.substring(nl + 1);
            if (status == 403) {
                cb.onBlocked("Tesla refused the inventory request (HTTP 403 Access Denied)");
                return;
            }
            if (status != 200) {
                cb.onError("Inventory API returned " + status + ": "
                        + body.substring(0, Math.min(200, body.length())));
                return;
            }

            JSONArray cars = new JSONObject(body).getJSONArray("results");
            int total = Math.min(cars.length(), maxCars);
            boolean truncated = cars.length() > maxCars;
            cb.onStatus("Found " + cars.length() + " listings. Checking " + total
                    + (truncated ? " (newest first, capped)" : "") + "...");

            int rev = 0, bad = 0, err = 0, cachedN = 0;
            for (int i = 0; i < total; i++) {
                if (STOP.get()) { cb.onAborted(i, total); haltScraper(); return; }
                JSONObject c = cars.getJSONObject(i);
                String vin = c.optString("VIN");
                String plate = firstNonEmpty(c, "LicensePlate", "LicencePlate",
                        "RegistrationNumber", "RegistrationPlate", "Plate");
                String regDate = firstNonEmpty(c, "FirstRegistrationDate", "RegistrationDate",
                        "FirstRegDate", "first_registration_date");
                // VIN is the primary identifier; plate is the fallback when no VIN.
                String carId = !vin.isEmpty() ? vin
                        : (!plate.isEmpty() ? "P:" + plate : "U:" + c.optString("VIN") + i);
                String trim = c.optString("TrimName", "Model Y");
                long price = c.optLong("TotalPrice", 0);
                boolean demo = c.optBoolean("IsDemo", false);
                long miles = c.optLong("Odometer", 0);
                String orderUrl = "https://www.tesla.com/en_GB/" + MODEL + "/order/" + vin
                        + "?titleStatus=new&redirect=no&postal="
                        + URLEncoder.encode(postcode, "UTF-8") + "#overview";

                // Same car is not re-checked within the TTL for the same postcode:
                // reuse the remembered result and show its original check time.
                Prefs.CachedCar mem = Prefs.getCachedCar(ctx, carId, postcode);
                if (mem != null) {
                    cachedN++;
                    if ("no".equals(mem.state)) bad++; else rev++;
                    JSONObject row = new JSONObject();
                    row.put("trim", trim);
                    row.put("price", price);
                    row.put("demo", demo);
                    row.put("miles", miles);
                    row.put("vinTail", vin.length() > 8 ? vin.substring(vin.length() - 8) : vin);
                    row.put("plate", plate);
                    row.put("regDate", regDate);
                    row.put("carId", carId);
                    row.put("url", orderUrl);
                    row.put("state", mem.state);
                    row.put("pickup", mem.pickup);
                    row.put("cachedWhen", mem.when);
                    cb.onCar(row);
                    continue;
                }

                cb.onStatus("Checking car " + (i + 1) + " of " + total + "...");
                String pickup;
                try {
                    loadScraper(orderUrl, 60000);
                    boolean found = false;
                    long deadline = System.currentTimeMillis() + 30000;
                    while (System.currentTimeMillis() < deadline && !STOP.get()) {
                        String has = evalScraper(
                                "document.body && document.body.innerText.includes('Pickup Location')",
                                10000);
                        if ("true".equals(has)) { found = true; break; }
                        Thread.sleep(1000);
                    }
                    if (!found) {
                        pickup = "";
                    } else {
                        pickup = evalScraper(
                                "(()=>{const t=document.body.innerText;"
                                + "const i=t.indexOf('Pickup Location');if(i<0)return '';"
                                + "const j=t.indexOf('Continue',i);"
                                + "return t.slice(i+'Pickup Location'.length, j>i?j:i+400).trim()})()",
                                10000);
                        if (pickup == null) pickup = "";
                        if (plate.isEmpty() || regDate.isEmpty()) {
                            String extra = evalScraper(
                                    "(()=>{const t=document.body.innerText;"
                                    + "const g=(l)=>{const i=t.indexOf(l);if(i<0)return '';"
                                    + "const s=t.slice(i+l.length).trim().split('\\n');"
                                    + "return s.length?s[0].trim():''};"
                                    + "return g('First Registration Date')+'\\u0001'"
                                    + "+(g('Licence Plate Number')||g('License Plate Number'))})()",
                                    10000);
                            if (extra != null && extra.contains("\u0001")) {
                                String[] parts = extra.split("\u0001", -1);
                                if (regDate.isEmpty() && parts.length > 0) regDate = parts[0].trim();
                                if (plate.isEmpty() && parts.length > 1) plate = parts[1].trim();
                            }
                        }
                    }
                } catch (Exception e) {
                    pickup = "ERROR: " + e.getMessage();
                }

                if (STOP.get()) { cb.onAborted(i, total); haltScraper(); return; }
                String lower = pickup.toLowerCase(Locale.ROOT);
                boolean failed = pickup.isEmpty() || pickup.startsWith("ERROR");
                boolean negative = lower.contains("not available") || lower.contains("not eligible")
                        || lower.contains(NO_PICKUP);
                String state;
                if (failed) { state = "error"; err++; }
                else if (negative) { state = "no"; bad++; }
                else { state = "review"; rev++; }

                String shownPickup = pickup.isEmpty() ? "(no Pickup Location section found)" : pickup;
                // Re-key on the scraped plate if the listing JSON had neither VIN nor plate.
                String storeId = !vin.isEmpty() ? vin : (!plate.isEmpty() ? "P:" + plate : carId);
                Prefs.putCachedCar(ctx, storeId, postcode, state, shownPickup); // errors are not cached
                JSONObject row = new JSONObject();
                row.put("trim", trim);
                row.put("price", price);
                row.put("demo", demo);
                row.put("miles", miles);
                row.put("vinTail", vin.length() > 8 ? vin.substring(vin.length() - 8) : vin);
                row.put("plate", plate);
                row.put("regDate", regDate);
                row.put("carId", storeId);
                row.put("url", orderUrl);
                row.put("state", state);
                row.put("pickup", shownPickup);
                row.put("cachedWhen", 0);
                cb.onCar(row);
            }
            cb.onDone(rev, bad, err, postcode, truncated, cachedN);
        } catch (Exception e) {
            cb.onError("Check failed: " + e.getMessage());
        }
    }
    }
