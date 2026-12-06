package com.gundil.music;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * Signs in to YouTube Music inside the app, so nobody has to export a
 * cookies.txt by hand. When the sign-in reaches music.youtube.com, the
 * YouTube cookies are written as a Netscape cookies.txt and given to the
 * page (window.onGoogleCookies), which sends them to the server's
 * PUT /api/google like a pasted file. The phone then forgets them.
 */
public class GoogleSignInActivity extends Activity {
    private static final String START = "https://accounts.google.com/ServiceLogin?service=youtube"
            + "&passive=true&continue=" + Uri.encode("https://music.youtube.com/");
    private static final String[] YT_URLS = {"https://music.youtube.com", "https://www.youtube.com", "https://youtube.com"};
    private static final String[] GOOGLE_URLS = {"https://accounts.google.com", "https://www.google.com", "https://google.com"};

    private WebView web;
    private boolean done;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        forgetGoogle(); // start signed out, so old or expired cookies are never sent

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#030303"));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        bar.setPadding(pad, pad / 2, pad / 2, pad / 2);
        TextView title = new TextView(this);
        title.setText("Sign in to YouTube Music");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> finishWith(null));
        bar.addView(cancel);
        root.addView(bar);

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        // Google refuses sign-in in apps that say they are a WebView ("; wv").
        ws.setUserAgentString(ws.getUserAgentString().replace("; wv", "").replaceAll("Version/[0-9.]+ ", ""));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String s = req.getUrl().getScheme();
                return s == null || !s.startsWith("http"); // stay inside: no app links, no intents
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                check(url);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                check(url);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                v.setPadding(b.left, b.top, b.right, Math.max(b.bottom, ime.bottom));
                return WindowInsets.CONSUMED;
            }
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        setContentView(root);
        root.requestApplyInsets();
        web.loadUrl(START);
    }

    /** Signed in once YouTube Music is open with YouTube's sign-in cookie. */
    private void check(String url) {
        if (done || url == null) return;
        String host = Uri.parse(url).getHost();
        if (host == null || !(host.equals("youtube.com") || host.endsWith(".youtube.com"))) return;
        String text = cookiesTxt();
        if (text != null) finishWith(text);
    }

    /** The YouTube cookies as a Netscape cookies.txt, or null when not signed in. */
    private static String cookiesTxt() {
        String raw = CookieManager.getInstance().getCookie("https://music.youtube.com");
        if (raw == null || !raw.contains("__Secure-3PAPISID=")) return null;
        // Android gives names and values only: the rest is what YouTube sets.
        long expires = System.currentTimeMillis() / 1000 + 365L * 24 * 3600;
        StringBuilder b = new StringBuilder("# Netscape HTTP Cookie File\n");
        for (String part : raw.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            b.append(".youtube.com\tTRUE\t/\tTRUE\t").append(expires).append('\t')
                    .append(p.substring(0, eq)).append('\t').append(p.substring(eq + 1)).append('\n');
        }
        return b.toString();
    }

    private void finishWith(String text) {
        if (done) return;
        done = true;
        WebHolder.js("window.onGoogleCookies && window.onGoogleCookies(" + (text == null ? "null" : JSONObject.quote(text)) + ")");
        finish();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else finishWith(null);
    }

    @Override
    protected void onDestroy() {
        if (!done) finishWith(null);
        if (web != null) {
            web.stopLoading();
            web.destroy();
            web = null;
        }
        // The server has its own copy now. This phone never uses YouTube
        // itself, so it keeps none: like closing a private window.
        forgetGoogle();
        super.onDestroy();
    }

    /** Removes this app's YouTube and Google cookies (and keeps the server's). */
    private static void forgetGoogle() {
        CookieManager cm = CookieManager.getInstance();
        expire(cm, YT_URLS, ".youtube.com");
        expire(cm, GOOGLE_URLS, ".google.com");
        cm.flush();
    }

    private static void expire(CookieManager cm, String[] urls, String domain) {
        for (String url : urls) {
            String raw = cm.getCookie(url);
            if (raw == null) continue;
            for (String part : raw.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) continue;
                String name = p.substring(0, eq);
                String gone = name + "=; Max-Age=0; Path=/; Secure";
                cm.setCookie(url, gone); // a cookie for this host only
                if (!name.startsWith("__Host-")) cm.setCookie(url, gone + "; Domain=" + domain);
            }
        }
    }
}
