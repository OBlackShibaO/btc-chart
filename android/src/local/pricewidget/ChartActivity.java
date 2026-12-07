package local.pricewidget;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.window.OnBackInvokedDispatcher;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * The full chart for one symbol: the same page as the web version (index.html, bundled in the app),
 * with its Yahoo requests answered by the app itself, so stocks work without a computer.
 */
public class ChartActivity extends Activity {
    /** A host reserved by Android for pages an app serves itself; nothing is sent to the network for it. */
    private static final String HOST = "appassets.androidplatform.net";
    private static final String PAGE = "https://" + HOST + "/index.html";
    private static final int BG = 0xFF0F1115;

    private WebView web;

    /** Opens the chart for a widget symbol (BTCTHB, PTT.BK, ^SET.BK, bn:/yf: prefixed...). */
    static Intent intent(Context c, String sym) {
        String id = (Quotes.isCrypto(sym) ? "bn:" : "yf:") + Quotes.code(sym);
        return new Intent(c, ChartActivity.class)
                .setData(new Uri.Builder().scheme("pricewidget").authority("chart").appendPath(id).build())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private static String id(Intent i) {
        Uri u = i == null ? null : i.getData();
        return u == null ? null : u.getLastPathSegment();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setBackgroundColor(BG);
        web = new WebView(this);
        web.setBackgroundColor(BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // watchlist, drawings and settings, as in the browser
        s.setTextZoom(100); // the page sizes its own text; a large system font would break its layout
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                return HOST.equals(u.getHost()) ? serve(u) : null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                // a link out of the page (such as the chart library's credit) opens in the browser
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }
        });
        // the window reaches under the status and navigation bars (Android 15+), so pad by their size;
        // the padding goes on a frame around the WebView, which doesn't keep its page out of its own padding
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = ins.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                top = b.top;
                bottom = b.bottom;
                left = b.left;
                right = b.right;
            } else {
                top = ins.getSystemWindowInsetTop();
                bottom = ins.getSystemWindowInsetBottom();
                left = ins.getSystemWindowInsetLeft();
                right = ins.getSystemWindowInsetRight();
            }
            v.setPadding(left, top, right, bottom);
            return ins;
        });
        setContentView(root);
        // Android 16 and later no longer call onBackPressed for this app, so back is also taken here
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        String id = id(getIntent());
        web.loadUrl(id == null ? PAGE : PAGE + "#" + Uri.encode(id));
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        String id = id(i);
        // switch symbol in the open page and show its chart; nothing is added to the page's history,
        // so back still leaves the chart. A page still loading reads the symbol from its address instead
        if (id != null && web != null) {
            String q = JSONObject.quote(id);
            web.evaluateJavascript("window.appOpen?appOpen(" + q + "):location.replace('#'+encodeURIComponent(" + q + "))", null);
        }
    }

    @Override
    public void onBackPressed() {
        back();
    }

    /** Back closes a panel open over the chart (the page adds a history entry for it), then the chart itself. */
    private void back() {
        if (web != null && web.canGoBack()) web.goBack();
        else finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    /** The page, the Thai stock names, and the Yahoo relay; anything else on this host does not exist. */
    private WebResourceResponse serve(Uri u) {
        String p = u.getPath() == null ? "/" : u.getPath();
        if (p.equals("/") || p.equals("/index.html")) return asset("index.html", "text/html");
        if (p.equals("/thai-stocks.json")) return asset("thai-stocks.json", "application/json");
        YahooProxy.Reply r = p.startsWith("/yf/") ? YahooProxy.handle(getApplicationContext(), u)
                : new YahooProxy.Reply(404, "{\"error\":\"not found\"}");
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        if (r.status == 429) h.put("Retry-After", String.valueOf(r.retryAfter));
        return new WebResourceResponse("application/json", "utf-8", r.status, reason(r.status), h,
                new ByteArrayInputStream(r.body));
    }

    private WebResourceResponse asset(String name, String mime) {
        try {
            InputStream in = getAssets().open(name);
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, "utf-8", 200, "OK", h, in);
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", new HashMap<>(),
                    new ByteArrayInputStream(new byte[0]));
        }
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 429: return "Too Many Requests";
            case 502: return "Bad Gateway";
            default: return status < 400 ? "OK" : "Error";
        }
    }
}
