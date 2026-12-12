package com.gundil.music;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.MutableContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Gundil Music for Android: shows the app served by your Gundil Music server
 * (a Raspberry Pi, Orange Pi or PC on your network) and keeps playing in the
 * background with a media notification, lock-screen and headset controls.
 */
public class MainActivity extends Activity {
    static final int PORT = 8338;
    private static final String SETUP_URL = "file:///android_asset/setup.html";

    /** The open screen, if any (music can play with none: see WebHolder). */
    static MainActivity instance;
    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static boolean authAsked;

    private WebView web;
    private View root;
    /** The page shows a video full screen: no system bars, nothing padded. */
    private boolean fullscreen;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("gundil", MODE_PRIVATE);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        instance = this;
        prefs = prefs(this);

        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true); // debug builds only, for automated tests
        }
        // "adb shell am start ... --es server 192.168.1.20" sets the server directly.
        String given = getIntent() != null ? getIntent().getStringExtra("server") : null;
        if (given != null && !normalize(given).isEmpty()) prefs.edit().putString("server", normalize(given)).apply();

        boolean reuse = WebHolder.web != null;
        if (reuse) {
            // Music kept playing after the app was swiped away: show the same page.
            web = WebHolder.web;
            WebHolder.detach();
            WebHolder.context.setBaseContext(this);
        } else {
            WebHolder.context = new MutableContextWrapper(this);
            web = new KeepPlayingWebView(WebHolder.context);
            WebHolder.web = web;
            setUp(web, getApplicationContext());
        }
        web.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.parseColor("#030303"));
        box.addView(web);
        root = box;
        keepClearOfSystemBars();
        setContentView(box);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        if (reuse) {
            // Already showing the app. A new screen starts with its bars shown,
            // so leave a full-screen video the page may still be showing.
            js("window.setFullscreen && setFullscreen(false)");
        } else if (state != null && !resumeOnLoad) {
            web.restoreState(state);
        } else {
            String server = prefs.getString("server", "");
            if (server.isEmpty()) showSetup(null);
            else web.loadUrl(pageUrl(server));
        }
    }

    /** Set when the page must carry on playing once it has loaded again. */
    static boolean resumeOnLoad;

    /** The server's page, told to play on when it was playing before it was closed. */
    static String pageUrl(String server) {
        boolean resume = resumeOnLoad;
        resumeOnLoad = false;
        return server + (resume ? "/?resume=1" : "/");
    }

    /** Loads the page without a screen, so music can carry on with the phone locked. */
    static void startHeadless(Context app) {
        String server = prefs(app).getString("server", "");
        if (server.isEmpty() || WebHolder.web != null) return;
        WebHolder.context = new MutableContextWrapper(app.getApplicationContext());
        WebView w = new KeepPlayingWebView(WebHolder.context);
        WebHolder.web = w;
        setUp(w, app.getApplicationContext());
        w.loadUrl(pageUrl(server));
    }

    /**
     * Once, when music first plays: ask Android to let Gundil Music run in
     * the background without battery limits. With them, some phones close
     * the app after the screen has been off a long time, music or not.
     */
    void askToRunInBackground() {
        if (Build.VERSION.SDK_INT < 23 || prefs.getBoolean("askedBattery", false)) return;
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return; // automated tests
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        prefs.edit().putBoolean("askedBattery", true).apply();
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) {
            // Not offered on this phone.
        }
    }

    /**
     * Android 15 draws apps under the status bar, the navigation or gesture
     * bar and the camera cutout. Keep the page clear of them (and of the
     * keyboard, which edge-to-edge apps must also make room for themselves).
     */
    private void keepClearOfSystemBars() {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (fullscreen) {
                v.setPadding(0, 0, 0, 0); // a full-screen video uses every pixel
                return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : insets.consumeSystemWindowInsets();
            }
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return WindowInsets.CONSUMED;
            }
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
    }

    /**
     * Shows a video full screen, or stops: hides the status and navigation
     * bars (a swipe from the edge shows them for a moment), keeps the screen
     * on, and for a wide video asked for with the full-screen button, turns
     * the screen sideways.
     */
    void setFullscreen(boolean on, boolean landscape) {
        fullscreen = on;
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                if (on) {
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.systemBars());
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            w.getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : 0);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = on ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            w.setAttributes(lp);
        }
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(on && landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (root != null) root.requestApplyInsets();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // Turning the phone sideways shows a playing video full screen (the page decides).
        js("window.gundilOrientation && window.gundilOrientation(" + (c.orientation == Configuration.ORIENTATION_LANDSCAPE) + ")");
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    // Deliberately no web.onPause(): the page must keep playing in the background.
    // The page is told instead, so it can stop the music video's picture (not the sound).

    @Override
    protected void onStart() {
        super.onStart();
        Updater.visible = true;
        Updater.check(this);
        Intent pending = pendingUpdate;
        if (pending != null && PlaybackService.instance == null) {
            pendingUpdate = null;
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(pending);
                else startService(pending);
            } catch (RuntimeException ignored) { }
        }
        // The page sends what's playing again, in case an update was lost in the background.
        if (web != null) js("window.gundilVisible && window.gundilVisible(true)");
    }

    /** A "now playing" update Android didn't let us start the service for (from the background). */
    static volatile Intent pendingUpdate;

    @Override
    protected void onStop() {
        if (web != null) js("window.gundilVisible && window.gundilVisible(false)");
        CookieManager.getInstance().flush(); // stay signed in to the server
        Updater.visible = false;
        Updater.maybeInstall(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        if (WebHolder.web != null && (isChangingConfigurations() || PlaybackService.playingHere())) {
            // Swiped away from Recents (or rotated) while music plays on this
            // phone: keep the page and the music going without a screen.
            WebHolder.detach();
        } else {
            stopService(new Intent(this, PlaybackService.class));
            WebHolder.destroy();
        }
        super.onDestroy();
    }

    /** Sets up a new WebView: settings, the page's bridge and its client. */
    @SuppressLint("SetJavaScriptEnabled")
    private static void setUp(WebView web, Context app) {
        web.setBackgroundColor(Color.parseColor("#030303"));
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setUserAgentString(ws.getUserAgentString() + " GundilMusicAndroid/" + BuildConfigVersion.name(app));
        if (Build.VERSION.SDK_INT >= 26) {
            // Keep the page's renderer as important as the app, even without a screen.
            web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }
        web.addJavascriptInterface(new Bridge(app), "GundilAndroid");
        watchPowerSave(app);
        web.setWebChromeClient(new Chrome());
        web.setWebViewClient(new Client(app));
    }

    private static boolean watchingPowerSave;

    /** Tells the page when the phone's Battery Saver goes on or off (its own Battery saver follows it). */
    private static void watchPowerSave(Context app) {
        if (watchingPowerSave) return;
        watchingPowerSave = true;
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                WebHolder.js("window.gundilPowerSave && window.gundilPowerSave(" + powerSave(c) + ")");
            }
        };
        IntentFilter f = new IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(r, f);
    }

    static boolean powerSave(Context c) {
        android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    private static final int PICK_FILE = 7;
    private static ValueCallback<Uri[]> picking;

    /**
     * Lets the page's file buttons (a playlist file to import, a cookies.txt
     * to link an account) open Android's file picker, from whichever screen
     * shows the page now: the WebView outlives screens while music plays.
     */
    static final class Chrome extends WebChromeClient {
        /**
         * A <video> without a poster asks for a default one. WebChromeClient's
         * default is null, and this WebView then crashes the whole app on
         * Bitmap.getWidth() (seen when a full-screen video turns sideways).
         */
        @Override
        public Bitmap getDefaultVideoPoster() {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (picking != null) picking.onReceiveValue(null);
            picking = null;
            MainActivity a = instance;
            if (a == null) {
                callback.onReceiveValue(null);
                return true;
            }
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*"); // CSV, TXT and M3U files come with all sorts of types
            try {
                a.startActivityForResult(Intent.createChooser(pick, "Choose a file"), PICK_FILE);
                picking = callback;
            } catch (Exception e) {
                callback.onReceiveValue(null);
            }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_FILE && picking != null) {
            picking.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            picking = null;
        }
    }

    /** Handles the page's links, sign-in prompts and errors. Holds no screen. */
    static final class Client extends WebViewClient {
        private final Context app;

        Client(Context app) { this.app = app; }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            String server = prefs(app).getString("server", "");
            if (u.getScheme() != null && u.getScheme().startsWith("http") && !server.isEmpty() && u.toString().startsWith(server)) {
                return false;
            }
            if ("file".equals(u.getScheme())) return false;
            // Links that leave the server (e.g. "Share" links) open in the browser.
            try { app.startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
            return true;
        }

        @Override
        public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler, String host, String realm) {
            SharedPreferences prefs = prefs(app);
            String user = prefs.getString("user", ""), pass = prefs.getString("pass", "");
            if (!authAsked && !user.isEmpty()) {
                authAsked = true;
                handler.proceed(user, pass);
                return;
            }
            MainActivity a = instance;
            if (a != null) a.askLogin(handler);
            else handler.cancel();
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            // The app's own files come with a saved copy, for opening it with the server off.
            return Shell.serve(app, prefs(app).getString("server", ""), req);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (url.startsWith("http")) authAsked = false;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            // The page's renderer crashed or was killed: start over instead of letting Android close the app.
            android.util.Log.w("GundilMusic", "WebView renderer gone (crash=" + detail.didCrash() + "), reloading");
            boolean wasPlaying = PlaybackService.playingHere();
            WebHolder.destroy();
            resumeOnLoad = wasPlaying;
            MainActivity a = instance;
            if (a != null) {
                a.recreate();
            } else if (wasPlaying) {
                // No screen open (the phone was locked, say): start the page
                // again in the background and carry on playing.
                startHeadless(app);
            } else {
                app.stopService(new Intent(app, PlaybackService.class));
            }
            return true;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (req.isForMainFrame() && !req.getUrl().toString().startsWith("file:")) {
                showSetup("Can't reach " + prefs(app).getString("server", "the server") + ". Check that it is running and that this phone is on the same network.");
            }
        }
    }

    @Override
    public void onBackPressed() {
        // Let the web app close its player or menus first.
        web.evaluateJavascript("window.gundilBack ? window.gundilBack() : false", value -> {
            if ("true".equals(value)) return;
            if (web.canGoBack()) web.goBack();
            else moveTaskToBack(true);
        });
    }

    static void showSetup(String error) {
        String url = SETUP_URL + (error != null ? "#error=" + Uri.encode(error) : "");
        if (WebHolder.web != null) WebHolder.web.loadUrl(url);
    }

    private void askLogin(HttpAuthHandler handler) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        EditText user = new EditText(this);
        user.setHint("User name");
        user.setText(prefs.getString("user", ""));
        EditText pass = new EditText(this);
        pass.setHint("Password");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(user);
        box.addView(pass);
        new AlertDialog.Builder(this)
                .setTitle("Sign in to Gundil Music")
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("Sign in", (d, w) -> {
                    prefs.edit().putString("user", user.getText().toString()).putString("pass", pass.getText().toString()).apply();
                    authAsked = true;
                    handler.proceed(user.getText().toString(), pass.getText().toString());
                })
                .setNegativeButton("Change server", (d, w) -> {
                    handler.cancel();
                    showSetup(null);
                })
                .show();
    }

    /** Runs a command in the web app, e.g. from the notification or headset buttons. */
    static void control(String cmd) {
        WebHolder.js("window.gundilControl && window.gundilControl('" + cmd + "')");
    }

    // ---------- talking to servers ----------

    static String normalize(String input) {
        String s = input.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        Uri u = Uri.parse(s);
        String host = u.getHost();
        if (host == null || host.isEmpty()) return "";
        int port = u.getPort() > 0 ? u.getPort() : (s.startsWith("https://") ? 443 : PORT);
        boolean defaultPort = (s.startsWith("https://") && port == 443);
        String h = host.contains(":") ? "[" + host + "]" : host;
        return u.getScheme() + "://" + h + (defaultPort ? "" : ":" + port);
    }

    /** Returns the server's /api/info, or null if it isn't a Gundil Music server. */
    static JSONObject probe(String base, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/api/info").openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs * 4);
            int code = c.getResponseCode();
            if (code == 401) {
                JSONObject o = new JSONObject();
                o.put("name", "Gundil Music");
                o.put("hostname", Uri.parse(base).getHost());
                o.put("locked", true);
                return o;
            }
            if (code != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0 && buf.size() < 65536) buf.write(b, 0, n);
                JSONObject o = new JSONObject(buf.toString("UTF-8"));
                return "Gundil Music".equals(o.optString("name")) ? o : null;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Finds Gundil Music servers on the local network (same /24 as this phone). */
    static List<JSONObject> scan(Context ctx) {
        List<JSONObject> found = Collections.synchronizedList(new ArrayList<>());
        String prefix = null;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network net = cm.getActiveNetwork();
            LinkProperties lp = net != null ? cm.getLinkProperties(net) : null;
            if (lp != null) {
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        prefix = ip.substring(0, ip.lastIndexOf('.') + 1);
                        break;
                    }
                }
            }
        } catch (Exception ignored) { }
        ExecutorService scanPool = Executors.newFixedThreadPool(48);
        List<String> bases = new ArrayList<>();
        bases.add("http://127.0.0.1:" + PORT); // a server running on this phone (Termux)
        if (prefix != null) for (int i = 1; i < 255; i++) bases.add("http://" + prefix + i + ":" + PORT);
        for (String base : bases) {
            scanPool.execute(() -> {
                JSONObject info = probe(base, 700);
                if (info != null) {
                    try { info.put("url", base); } catch (Exception ignored) { }
                    found.add(info);
                }
            });
        }
        scanPool.shutdown();
        try { scanPool.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        scanPool.shutdownNow();
        return found;
    }

    private void js(String code) {
        WebHolder.js(code);
    }

    /**
     * Methods the web pages can call as window.GundilAndroid.*. It lives as
     * long as the WebView, so it uses the application, not a screen.
     */
    static final class Bridge {
        private final Context app;
        private final SharedPreferences prefs;

        Bridge(Context app) {
            this.app = app;
            this.prefs = prefs(app);
        }

        private static void js(String code) {
            WebHolder.js(code);
        }

        @JavascriptInterface
        public String server() {
            return prefs.getString("server", "");
        }

        @JavascriptInterface
        public void scan() {
            pool.execute(() -> {
                JSONArray arr = new JSONArray();
                for (JSONObject o : MainActivity.scan(app)) arr.put(o);
                js("window.onServers && window.onServers(" + arr + ")");
            });
        }

        @JavascriptInterface
        public void connect(String input) {
            String base = normalize(input);
            if (base.isEmpty()) {
                js("window.onConnectError && window.onConnectError('Enter the server address, like 192.168.1.20')");
                return;
            }
            pool.execute(() -> {
                JSONObject info = probe(base, 4000);
                if (info == null) {
                    js("window.onConnectError && window.onConnectError(" + JSONObject.quote("No Gundil Music server answered at " + base) + ")");
                    return;
                }
                prefs.edit().putString("server", base).apply();
                WebHolder.ui.post(() -> {
                    if (WebHolder.web == null) return;
                    WebHolder.web.clearHistory();
                    WebHolder.web.loadUrl(base + "/");
                });
            });
        }

        @JavascriptInterface
        public void changeServer() {
            WebHolder.ui.post(() -> showSetup(null));
        }

        /** The page shows a video full screen, or stops (see MainActivity.setFullscreen). */
        @JavascriptInterface
        public void fullscreen(boolean on, boolean landscape) {
            WebHolder.ui.post(() -> {
                MainActivity a = instance;
                if (a != null) a.setFullscreen(on, landscape);
            });
        }

        /** What the notification shows now (see PlaybackService.describe). */
        @JavascriptInterface
        public String playbackInfo() {
            return PlaybackService.describe();
        }

        /** "Check for updates": checks GitHub now; the page hears back in window.onAppUpdate. */
        @JavascriptInterface
        public void checkUpdate() {
            Updater.checkNow(app);
        }

        /** Opens Google's sign-in; the page gets the cookies in window.onGoogleCookies. */
        @JavascriptInterface
        public void googleSignIn() {
            WebHolder.ui.post(() -> {
                MainActivity a = instance;
                if (a != null) a.startActivity(new Intent(a, GoogleSignInActivity.class));
                else js("window.onGoogleCookies && window.onGoogleCookies(null)");
            });
        }

        /** The server's update channel: "prerelease" or "production". */
        @JavascriptInterface
        public void setUpdateChannel(String channel) {
            if ("prerelease".equals(channel) || "production".equals(channel))
                prefs(app).edit().putString("updateChannel", channel).apply();
        }

        /** The phone's Battery Saver is on. */
        @JavascriptInterface
        public boolean powerSave() {
            return MainActivity.powerSave(app);
        }

        @JavascriptInterface
        public String version() {
            return Updater.describe(app);
        }

        /** The web app reports what is playing so the notification can show it. */
        @JavascriptInterface
        public void update(String json) {
            try {
                JSONObject o = new JSONObject(json);
                Intent i = new Intent(app, PlaybackService.class);
                i.setAction(PlaybackService.ACTION_UPDATE);
                i.putExtra("title", o.optString("title"));
                i.putExtra("id", o.optString("id"));
                i.putExtra("album", o.optString("album"));
                i.putExtra("artist", o.optString("artist"));
                i.putExtra("thumb", o.optString("thumb"));
                i.putExtra("playing", o.optBoolean("playing"));
                i.putExtra("interrupted", o.optBoolean("interrupted"));
                if (o.optBoolean("playing") && o.optBoolean("local", true)) {
                    WebHolder.ui.post(() -> { MainActivity a = instance; if (a != null) a.askToRunInBackground(); });
                }
                i.putExtra("local", o.optBoolean("local", true));
                i.putExtra("streaming", o.optBoolean("streaming", true)); // still downloading the song (older pages: assume so)
                i.putExtra("hasTrack", o.optBoolean("hasTrack"));
                i.putExtra("where", o.optString("where"));
                i.putExtra("position", o.optLong("position"));
                i.putExtra("duration", o.optLong("duration"));
                if (o.optBoolean("hasTrack")) {
                    PlaybackService svc = PlaybackService.instance;
                    if (svc != null) {
                        WebHolder.ui.post(() -> svc.apply(i)); // already running: no new start needed
                    } else {
                        try {
                            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
                            else app.startService(i);
                            pendingUpdate = null;
                        } catch (RuntimeException e) {
                            // Not allowed from the background: start it when the app is next on screen.
                            pendingUpdate = i;
                        }
                    }
                } else {
                    app.stopService(new Intent(app, PlaybackService.class));
                }
                if (!o.optBoolean("playing")) WebHolder.ui.post(() -> Updater.maybeInstall(app));
            } catch (Exception ignored) { }
        }
    }

    /**
     * A WebView that never learns it was hidden. When the app is minimised or
     * the screen turns off, Android tells WebViews they are invisible and
     * Chromium then throttles the page and may suspend its media. Gundil
     * Music must keep playing and moving to the next song, so we always
     * report "visible".
     */
    static final class KeepPlayingWebView extends WebView {
        KeepPlayingWebView(Context c) { super(c); }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            if (visibility != android.view.View.GONE) super.onWindowVisibilityChanged(android.view.View.VISIBLE);
        }
    }

    /** Reads versionName from the package (no BuildConfig needed). */
    static final class BuildConfigVersion {
        static String name(Context c) {
            try {
                return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "";
            }
        }
    }
}
