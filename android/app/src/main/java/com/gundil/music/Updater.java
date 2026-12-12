package com.gundil.music;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the app on the newest release (GitHub's "latest"). A release can be
 * replaced by a rebuild of the same version, so a new one is told apart by
 * its commit: when
 * the release's commit differs from the one this APK was built from (the
 * "gundil.commit" meta-data), the APK for this phone is downloaded, checked
 * against SHA256SUMS.txt, and installed.
 *
 * The first update asks once (Android's own install prompt, and the first
 * time "allow installs from this app"); it is then shown while the app is
 * open. After that this app is the installer of record and, on Android 12+,
 * later updates install without asking, while the app is in the background.
 * Never while music plays on this phone: installing closes the app.
 */
public final class Updater {
    private static final String TAG = "GundilMusic";
    private static final String RELEASE = "https://api.github.com/repos/monarsh/Gundil-Music/releases/latest";
    // All releases, pre-releases included, for the "prerelease" update channel.
    private static final String RELEASES = "https://api.github.com/repos/monarsh/Gundil-Music/releases?per_page=30";
    private static final long EVERY = 3600_000L; // every hour
    private static final ExecutorService one = Executors.newSingleThreadExecutor();

    /** The app's screen is showing (set by MainActivity). */
    static volatile boolean visible;
    /** A checked APK of a newer release, ready to install. */
    private static volatile File ready;
    private static volatile boolean installing;
    /** Android's install prompt, waiting for the app to be on screen. */
    static volatile Intent pendingPrompt;

    private Updater() { }

    private static Context appContext;
    /** Checks again every hour while the app runs. */
    private static final Runnable tick = () -> { if (appContext != null) check(appContext); };

    /** Checks for a new release (at most hourly), and installs it when it can. */
    static void check(Context ctx) {
        Context app = ctx.getApplicationContext();
        appContext = app;
        WebHolder.ui.removeCallbacks(tick);
        WebHolder.ui.postDelayed(tick, EVERY);
        one.execute(() -> {
            try {
                if (ready == null) download(app, false);
            } catch (Exception e) {
                Log.w(TAG, "update check: " + e);
            }
            WebHolder.ui.post(() -> maybeInstall(app));
        });
    }

    /**
     * "Check for updates" in the app: checks now and installs at once (the
     * person asked, so even while the app shows). Tells the page how it went
     * with window.onAppUpdate(message, installing).
     */
    static void checkNow(Context ctx) {
        Context app = ctx.getApplicationContext();
        one.execute(() -> {
            try {
                String r = ready != null ? "downloaded" : download(app, true);
                if (ready == null) {
                    report(r, false);
                    return;
                }
                report("Installing the new version of the app…", true);
                if (installing) return;
                installing = true;
                install(app, ready);
            } catch (Exception e) {
                installing = false;
                report("Couldn't update the app: " + e.getMessage(), false);
            }
        });
    }

    private static void report(String message, boolean installing) {
        WebHolder.js("window.onAppUpdate && window.onAppUpdate(" + JSONObject.quote(message) + "," + installing + ")");
    }

    private static String meta(Context app, String name) {
        try {
            ApplicationInfo ai = app.getPackageManager().getApplicationInfo(app.getPackageName(), PackageManager.GET_META_DATA);
            Bundle md = ai.metaData;
            String c = md != null ? md.getString(name) : null;
            return c != null ? c : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String ownCommit(Context app) {
        return meta(app, "gundil.commit");
    }

    /**
     * The hourly check downloads only on Wi-Fi or another unmetered network,
     * and not while the phone's Battery Saver is on or the battery is below
     * 20% and not charging.
     */
    private static boolean goodTime(Context app) {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null || cm.isActiveNetworkMetered()) return false;
        if (MainActivity.powerSave(app)) return false;
        Intent b = app.registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return true;
        int level = b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
        boolean charging = b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0;
        return charging || level < 0 || level * 100 >= 20 * scale;
    }

    /** When this APK's commit was made (ms), or 0. */
    private static long built(Context app) {
        try {
            return Long.parseLong(meta(app, "gundil.built").substring(1)) * 1000;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Downloads a newer release's APK into ready; returns what it found. */
    private static String download(Context app, boolean force) throws Exception {
        String own = ownCommit(app);
        if (own.length() < 7) return "This app is a test build: it doesn't update itself."; // never replace it
        SharedPreferences prefs = MainActivity.prefs(app);
        long now = System.currentTimeMillis();
        if (!force && now - prefs.getLong("updateChecked", 0) < EVERY - 60_000) return "";
        if (!force && !goodTime(app)) return ""; // tried again next hour; "Check for updates" always goes
        prefs.edit().putLong("updateChecked", now).apply();

        // The server's Settings choose the channel; the page tells the app.
        boolean pre = !"production".equals(prefs.getString("updateChannel", "prerelease"));
        JSONObject rel = null;
        long published = 0;
        if (pre) {
            JSONArray all = new JSONArray(new String(get(RELEASES, 8 << 20), "UTF-8"));
            for (int i = 0; i < all.length(); i++) {
                JSONObject r = all.getJSONObject(i);
                if (r.optBoolean("draft")) continue;
                long p = published(r);
                if (rel == null || p > published) { rel = r; published = p; }
            }
            if (rel == null) return "GitHub gave no release.";
        } else {
            rel = new JSONObject(new String(get(RELEASE, 1 << 20), "UTF-8"));
            published = published(rel);
        }
        String commit = rel.optString("target_commitish");
        if (commit.length() < 7) return "GitHub gave no release.";
        int n = Math.min(own.length(), commit.length());
        if (own.substring(0, n).equalsIgnoreCase(commit.substring(0, n))) return "The app is up to date.";
        // Never go back to a release published before this APK's commit was made.
        long built = built(app);
        if (built > 0 && published <= built) return "The app is up to date.";

        String want = apkSuffix(), apkUrl = null, apkName = null, sumsUrl = null;
        JSONArray assets = rel.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            String name = a.optString("name");
            if (name.endsWith(want)) { apkName = name; apkUrl = a.optString("browser_download_url"); }
            if (name.equals("SHA256SUMS.txt")) sumsUrl = a.optString("browser_download_url");
        }
        if (apkUrl == null || sumsUrl == null) {
            prefs.edit().remove("updateChecked").apply(); // still being published: look again next time
            return "A new release is being published. Try again in a few minutes.";
        }
        String sum = null;
        for (String line : new String(get(sumsUrl, 1 << 16), "UTF-8").split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length == 2 && f[1].replace("*", "").equals(apkName)) sum = f[0].toLowerCase();
        }
        if (sum == null) return "A new release is being published. Try again in a few minutes.";
        byte[] apk = get(apkUrl, 200 << 20);
        if (!sum.equals(sha256(apk))) throw new Exception(apkName + " does not match SHA256SUMS.txt");
        File f = new File(app.getCacheDir(), "update.apk");
        try (OutputStream out = new FileOutputStream(f)) { out.write(apk); }
        Log.i(TAG, "update: release " + rel.optString("tag_name") + " (" + commit.substring(0, 7) + ") downloaded");
        ready = f;
        return "downloaded";
    }

    /** When GitHub published the release, in ms, or 0. */
    private static long published(JSONObject rel) {
        try {
            java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
            iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC")); // GitHub's form; java.time needs Android 8
            return iso.parse(rel.optString("published_at")).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    /** This phone's APK in the release: the one for its CPU, else the universal one. */
    private static String apkSuffix() {
        String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
        if (abi.equals("arm64-v8a")) return "-android-arm64.apk";
        if (abi.equals("armeabi-v7a")) return "-android-armv7.apk";
        return "-android-universal.apk";
    }

    /** Installs a downloaded update when that won't stop music or surprise anyone. */
    static void maybeInstall(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (visible && pendingPrompt != null) {
            Intent p = pendingPrompt;
            pendingPrompt = null;
            MainActivity a = MainActivity.instance;
            if (a != null) try { a.startActivity(p); } catch (Exception ignored) { }
            return;
        }
        File f = ready;
        if (f == null || installing || PlaybackService.playingHere()) return;
        // Without a prompt, install while the app is away; with one, while it shows.
        if (silent(app) == visible) return;
        installing = true;
        one.execute(() -> {
            try {
                install(app, f);
            } catch (Exception e) {
                Log.w(TAG, "update install: " + e);
                installing = false;
            }
        });
    }

    /** Android 12+ lets the installer of record update its app without asking. */
    private static boolean silent(Context app) {
        if (Build.VERSION.SDK_INT < 31) return false;
        try {
            String by = app.getPackageManager().getInstallSourceInfo(app.getPackageName()).getInstallingPackageName();
            return app.getPackageName().equals(by);
        } catch (Exception e) {
            return false;
        }
    }

    private static void install(Context app, File f) throws Exception {
        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("app.apk", 0, f.length())) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                s.fsync(out);
            }
            Intent done = new Intent(app, Done.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(app, id, done, flags).getIntentSender());
        }
        Log.i(TAG, "update: installing");
    }

    /** Hears how the install went; shows Android's prompt when it needs one. */
    public static final class Done extends BroadcastReceiver {
        @Override
        public void onReceive(Context ctx, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent prompt = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (prompt != null) {
                    prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    pendingPrompt = prompt;
                    maybeInstall(ctx);
                }
                return;
            }
            installing = false;
            if (status != PackageInstaller.STATUS_SUCCESS) {
                // Refused or cancelled: ask again at the next check, not at once.
                String why = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Log.w(TAG, "update: not installed (" + why + ")");
                report("The app update was not installed" + (why != null ? ": " + why : "."), false);
                ready = null;
            }
        }
    }

    private static byte[] get(String url, int max) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false); // GitHub sends downloads to another host
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "gundil-music-android-updater");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                    continue;
                }
                if (code != 200) throw new Exception(url + ": HTTP " + code);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        buf.write(b, 0, n);
                        if (buf.size() > max) throw new Exception(url + ": too big");
                    }
                    return buf.toByteArray();
                }
            } finally {
                c.disconnect();
            }
        }
        throw new Exception(url + ": too many redirects");
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** The version shown in About: "1.0 (5cc4b94)". */
    static String describe(Context app) {
        String c = ownCommit(app);
        String v = MainActivity.BuildConfigVersion.name(app);
        return c.length() >= 7 ? v + " (" + c.substring(0, 7) + ")" : v;
    }
}
