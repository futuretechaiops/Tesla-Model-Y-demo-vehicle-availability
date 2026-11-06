package com.modelywatch.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;

import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {

    private WebView ui;
    private WebView scraper;
    private volatile boolean running = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        ui = new WebView(this);
        ui.getSettings().setJavaScriptEnabled(true);
        ui.getSettings().setDomStorageEnabled(true);
        ui.getSettings().setAllowContentAccess(false);
        ui.addJavascriptInterface(new UiBridge(), "Android");
        ui.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null && url.startsWith("file://")) {
                    return false; // local asset UI only
                }
                if (url != null && url.startsWith("http")) {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                }
                return true; // never load remote or unknown schemes into this WebView
            }
        });
        ui.loadUrl("file:///android_asset/index.html");

        scraper = new WebView(this);
        scraper.getSettings().setJavaScriptEnabled(true);
        scraper.getSettings().setDomStorageEnabled(true);

        root.addView(ui, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(scraper, new LinearLayout.LayoutParams(2, 2));
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }

        // Up to three automatic checks a day. Initial delay avoids an extra run
        // right at first open; WorkManager may also delay runs (Doze), and the
        // worker itself enforces a hard cap of 3 starts per rolling 24 hours.
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(CheckWorker.class, 8, TimeUnit.HOURS)
                .setInitialDelay(8, TimeUnit.HOURS)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "tesla-check", ExistingPeriodicWorkPolicy.KEEP, req);
    }

    private void js(String code) {
        ui.post(() -> ui.evaluateJavascript(code, null));
    }

    private void setStatus(String msg) {
        js("setStatus(" + JSONObject.quote(msg) + ")");
    }

    private void runCheck() {
        running = true;
        js("busy(true);clearResults()");
        String pc = Prefs.getPostcode(this);
        new Thread(() -> {
            if (!Checker.RUNNING.compareAndSet(false, true)) {
                setStatus("A check is already running - wait for it to finish.");
                js("busy(false)");
                running = false;
                return;
            }
            try {
                final Map<String, String> seenThisRun = new HashMap<>();
                final JSONArray rowsThisRun = new JSONArray();
                new Checker(this, scraper).run(pc, 50, new Checker.Callback() {
                    public void onStatus(String msg) { setStatus(msg); }
                    public void onCar(JSONObject row) {
                        js("addResult(" + row.toString() + ")");
                        rowsThisRun.put(row);
                        String id = row.optString("carId");
                        String state = row.optString("state");
                        if (!id.isEmpty() && !state.isEmpty() && !"error".equals(state)) {
                            seenThisRun.put(id, state);
                        }
                    }
                    public void onDone(int rev, int bad, int err, String postcode, boolean truncated, int cached) {
                        // Manual results count as shown: background checks won't re-notify them.
                        Prefs.markSeen(MainActivity.this, seenThisRun, postcode);
                        Db.recordRun(MainActivity.this, "manual", postcode, rev, bad, err, cached,
                                "completed", rowsThisRun);
                        String ts = new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.UK).format(new Date());
                        String resumed = "";
                        if (Prefs.isAutoPaused(MainActivity.this)) {
                            Prefs.setAutoPaused(MainActivity.this, false, "");
                            Prefs.setLastAuto(MainActivity.this, "Resumed after your successful manual check on " + ts);
                            resumed = " Tesla access worked, so automatic checks are resumed.";
                            js("refreshAuto()");
                        }
                        setStatus("Done. " + rev + " to review on the order page, " + bad
                                + " not available for " + postcode + ", " + err + " could not be checked."
                                + (truncated ? " (Checked the first 50 listings.)" : "")
                                + (cached > 0 ? " " + cached + " car(s) reused from memory - their original check times are shown." : "")
                                + " Always confirm pickup on the car's order page. Checked " + ts + "." + resumed);
                    }
                    public void onError(String msg) { setStatus(msg); }
                    public void onAborted(int done, int total) {
                        setStatus("Stopped after " + done + " of " + total
                                + " cars. Partial results above; cars already checked stay remembered.");
                    }
                    public void onBlocked(String msg) {
                        String ts = new SimpleDateFormat("d MMM, HH:mm", Locale.UK).format(new Date());
                        Prefs.setAutoPaused(MainActivity.this, true,
                                "Tesla refused access (HTTP 403) on " + ts);
                        Prefs.setLastAuto(MainActivity.this, "Paused " + ts + " - Tesla refused access (HTTP 403)");
                        setStatus(msg + ". Automatic checks are paused - use Resume automatic checks when you want to try again.");
                        js("refreshAuto()");
                    }
                });
            } finally {
                Checker.RUNNING.set(false);
                js("busy(false)");
                running = false;
            }
        }).start();
    }

    class UiBridge {
        @JavascriptInterface
        public void startCheck() {
            if (!running) runCheck();
        }

        @JavascriptInterface
        public String getPostcode() {
            return Prefs.getPostcode(MainActivity.this);
        }

        @JavascriptInterface
        public boolean setPostcode(String pc) {
            return Prefs.setPostcode(MainActivity.this, pc);
        }

        @JavascriptInterface
        public String getHistory(String sort) {
            JSONObject o = new JSONObject();
            try {
                o.put("runs", Db.recentRuns(MainActivity.this));
                o.put("cars", Db.latestCars(MainActivity.this, sort));
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public void stopCheck() {
            Checker.requestStop();
            setStatus("Stopping - the check will halt at the next safe point. The automatic schedule is unaffected.");
        }

        @JavascriptInterface
        public boolean isAutoPaused() {
            return Prefs.isAutoPaused(MainActivity.this);
        }

        @JavascriptInterface
        public String getAutoStatus() {
            return Prefs.getLastAuto(MainActivity.this);
        }

        @JavascriptInterface
        public void resumeAutoChecks() {
            Prefs.setAutoPaused(MainActivity.this, false, "");
            Prefs.setLastAuto(MainActivity.this,
                    "Resumed by you - the next scheduled check will run normally (max 3 per day)");
        }
    }
}
