package local.pricewidget;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Answers the chart page's /yf/ requests inside the app, the way server.py does on the Mac:
 * the same few Yahoo Finance endpoints, the same checks on what is asked, a short cache,
 * and nothing sent while Yahoo has asked to slow down.
 */
final class YahooProxy {
    private static final String[] UPSTREAM = {"https://query1.finance.yahoo.com", "https://query2.finance.yahoo.com"};
    private static final Pattern SYMBOL = Pattern.compile("[A-Za-z0-9.\\-^=]{1,24}");
    private static final Set<String> INTERVALS = new HashSet<>(Arrays.asList(
            "1m", "2m", "5m", "15m", "30m", "60m", "90m", "1h", "1d", "5d", "1wk", "1mo", "3mo"));
    private static final Set<String> RANGES = new HashSet<>(Arrays.asList(
            "1d", "5d", "1mo", "3mo", "6mo", "1y", "2y", "5y", "10y", "ytd", "max"));
    private static final long TTL = 10_000, BAD_TTL = 60_000;

    /** Yahoo path -> answer, reused by identical requests for TTL (or BAD_TTL for a 4xx). */
    private static final Map<String, Reply> CACHE = new HashMap<>();

    static final class Reply {
        final int status;
        final byte[] body;
        final long at = System.currentTimeMillis();
        int retryAfter;

        Reply(int status, String body) {
            this(status, body.getBytes(StandardCharsets.UTF_8));
        }

        Reply(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }
    }

    private YahooProxy() {}

    static Reply handle(Context c, Uri u) {
        String p = u.getPath() == null ? "" : u.getPath();
        String path;
        switch (p) {
            case "/yf/ping":
                return new Reply(200, "{\"ok\":true}");
            case "/yf/chart": {
                String sym = arg(u, "symbol"), iv = arg(u, "interval"), rg = arg(u, "range");
                if (!SYMBOL.matcher(sym).matches() || !INTERVALS.contains(iv) || !RANGES.contains(rg))
                    return new Reply(400, "{\"error\":\"bad parameters\"}");
                path = "/v8/finance/chart/" + enc(sym) + "?interval=" + iv + "&range=" + rg + "&includePrePost=false";
                break;
            }
            case "/yf/spark": {
                List<String> syms = new ArrayList<>();
                for (String s : arg(u, "symbols").split(","))
                    if (SYMBOL.matcher(s).matches() && syms.size() < 20) syms.add(s);
                if (syms.isEmpty()) return new Reply(400, "{\"error\":\"no symbols\"}");
                path = "/v7/finance/spark?symbols=" + enc(String.join(",", syms)) + "&range=1d&interval=1d";
                break;
            }
            case "/yf/search": {
                String q = arg(u, "q");
                if (q.length() > 40) q = q.substring(0, 40);
                if (q.isEmpty()) return new Reply(400, "{\"error\":\"empty query\"}");
                path = "/v1/finance/search?q=" + enc(q) + "&quotesCount=12&newsCount=0&listsCount=0";
                break;
            }
            default:
                return new Reply(404, "{\"error\":\"not found\"}");
        }
        return fetch(c, path);
    }

    private static Reply fetch(Context c, String path) {
        long now = System.currentTimeMillis();
        synchronized (CACHE) {
            Reply hit = CACHE.get(path);
            if (hit != null && now - hit.at < (hit.status == 200 ? TTL : BAD_TTL)) return hit;
        }
        if (Quotes.quietNow(c)) return slowDown(c);
        Reply r = new Reply(502, "{\"error\":\"Yahoo Finance unreachable\"}");
        for (String base : UPSTREAM) {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(base + path).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(12000);
                h.setRequestProperty("User-Agent", Quotes.UA);
                h.setRequestProperty("Accept", "application/json");
                int code = h.getResponseCode();
                if (code == 429) {
                    int after = 0;
                    try {
                        after = Integer.parseInt(String.valueOf(h.getHeaderField("Retry-After")).trim());
                    } catch (NumberFormatException ignored) {
                    }
                    h.disconnect();
                    Quotes.yahooBackoff(c, after);
                    return slowDown(c);
                }
                InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
                byte[] body = in == null ? "{}".getBytes(StandardCharsets.UTF_8) : read(in);
                h.disconnect();
                // the page can't take a redirect or an odd status as an answer
                r = new Reply(code >= 200 && code < 300 || code >= 400 && code < 600 ? code : 502, body);
                if (code < 500) break;
            } catch (IOException e) {
                r = new Reply(502, "{\"error\":" + JSONObject.quote("Yahoo Finance unreachable: " + e.getMessage()) + "}");
            }
        }
        if (r.status == 200 || r.status >= 400 && r.status < 500) {
            synchronized (CACHE) {
                if (CACHE.size() > 400) CACHE.clear();
                CACHE.put(path, r);
            }
        }
        return r;
    }

    /** A 429 for the page, saying how many seconds are left (the page then waits and shows a notice). */
    private static Reply slowDown(Context c) {
        long left = Store.prefs(c).getLong("yquiet", 0) - System.currentTimeMillis();
        int sec = (int) Math.max(1, (left + 999) / 1000);
        Reply r = new Reply(429, "{\"error\":\"Yahoo Finance asked to slow down\",\"retry_after\":" + sec + "}");
        r.retryAfter = sec;
        return r;
    }

    private static String arg(Uri u, String k) {
        String v = u.getQueryParameter(k);
        return v == null ? "" : v.trim();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (IOException e) {
            return s;
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = is.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
