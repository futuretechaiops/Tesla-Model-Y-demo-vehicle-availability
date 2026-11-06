package com.modelywatch.app;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class CheckWorker extends Worker {

    public CheckWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    private static String now() {
        return new SimpleDateFormat("d MMM, HH:mm", Locale.UK).format(new Date());
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        String pc = Prefs.getPostcode(ctx);
        // Terminal-block handling: a 403 pauses automatic checks until the
        // user resumes them in the app. No timer-based resume, no retries.
        if (Prefs.isAutoPaused(ctx)) {
            return Result.success();
        }
        if (!Checker.RUNNING.compareAndSet(false, true)) {
            return Result.success(); // a manual check is running; skip this cycle
        }
        if (!Prefs.recordAutoStart(ctx)) {
            Checker.RUNNING.set(false);
            Prefs.setLastAuto(ctx, "Skipped - " + Prefs.MAX_AUTO_PER_DAY
                    + " automatic checks already ran in the last 24 hours");
            return Result.success();
        }
        try {
            final CountDownLatch done = new CountDownLatch(1);
            final int[] counts = new int[5]; // review, notAvailable, errors, truncated, cached
            final String[] errMsg = new String[1];
            final Map<String, String> seenThisRun = new HashMap<>();
            final org.json.JSONArray rowsThisRun = new org.json.JSONArray();
            final int[] changes = new int[2]; // new-to-review, flipped-to-review
            // Cap background checks at 20 cars to stay inside worker time limits.
            new Checker(ctx, null).run(pc, 20, new Checker.Callback() {
                public void onStatus(String msg) {}
                public void onCar(org.json.JSONObject row) {
                    rowsThisRun.put(row);
                    String id = row.optString("carId");
                    String state = row.optString("state");
                    if (id.isEmpty() || state.isEmpty() || "error".equals(state)) return;
                    String prior = Prefs.getSeenState(ctx, id, pc);
                    if ("review".equals(state) && prior == null) changes[0]++;
                    else if ("review".equals(state) && "no".equals(prior)) changes[1]++;
                    seenThisRun.put(id, state);
                }
                public void onDone(int rev, int bad, int err, String postcode, boolean truncated, int cached) {
                    counts[0] = rev; counts[1] = bad; counts[2] = err; counts[3] = truncated ? 1 : 0;
                    counts[4] = cached;
                    done.countDown();
                }
                public void onError(String msg) {
                    errMsg[0] = msg;
                    done.countDown();
                }
                public void onAborted(int done2, int total) {
                    Prefs.setLastAuto(ctx, "Stopped by you at " + now());
                    done.countDown();
                }
                public void onBlocked(String msg) {
                    Prefs.setAutoPaused(ctx, true,
                            "Tesla refused access (HTTP 403) during a scheduled check on " + now());
                    Prefs.setLastAuto(ctx, "Paused " + now() + " - Tesla refused access (HTTP 403)");
                    Notify.show(ctx, "Automatic Model Y checks paused",
                            "Tesla refused access (HTTP 403). Automatic checks stay paused "
                            + "until you resume them in the app.");
                    done.countDown();
                }
            });
            // Worker hard limit is 10 min; finish before that.
            boolean finished = done.await(9, TimeUnit.MINUTES);
            if (!finished) {
                Prefs.setLastAuto(ctx, "Timed out " + now() + " - did not finish in time");
                Notify.show(ctx, "Model Y check timed out",
                        "The scheduled check did not finish. Open the app to check manually.");
            } else if (errMsg[0] != null) {
                String m = errMsg[0];
                Prefs.setLastAuto(ctx, "Failed " + now() + " - "
                        + m.substring(0, Math.min(120, m.length())));
                Notify.show(ctx, "Model Y check failed", m);
            } else {
                Prefs.markSeen(ctx, seenThisRun, pc);
                Db.recordRun(ctx, "auto", pc, counts[0], counts[1], counts[2], counts[4],
                        "completed", rowsThisRun);
                Prefs.setLastAuto(ctx, "Checked " + now() + ": " + counts[0] + " to review ("
                        + changes[0] + " new, " + changes[1] + " changed), "
                        + counts[1] + " not available, " + counts[2] + " not checked"
                        + (counts[4] > 0 ? ", " + counts[4] + " from memory" : "")
                        + (counts[3] == 1 ? " (first 20 listings only)" : ""));
                // Change-only notifications: alert for NEW review cars or cars whose
                // state flipped to review. Unchanged cars stay silent.
                if (changes[0] + changes[1] > 0) {
                    StringBuilder t = new StringBuilder();
                    if (changes[0] > 0) t.append(changes[0]).append(" new Model Y car(s) to review");
                    if (changes[1] > 0) {
                        if (t.length() > 0) t.append(", ");
                        t.append(changes[1]).append(" changed to review");
                    }
                    Notify.show(ctx, t.toString(),
                            "Postcode " + pc + ". Open the app and confirm pickup on Tesla's order page before acting.");
                }
            }
            // Zero-to-review runs stay silent. No retries: the next scheduled
            // run is the only retry, and a 403 pauses automatic checks outright.
            return Result.success();
        } catch (Exception e) {
            return Result.success();
        } finally {
            Checker.RUNNING.set(false);
        }
    }
}
