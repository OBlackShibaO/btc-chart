package local.pricewidget;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches prices: crypto from Binance, everything else (stocks, indices, gold, FX) from Yahoo Finance.
 * Yahoo is asked in one batched request per refresh, at most once a minute, and not at all while it
 * has asked us to slow down (HTTP 429).
 */
final class Quotes {
    static final String UA = "Mozilla/5.0 (compatible; local-price-widget/1.5; personal use)";
    private static final String[] BINANCE = {"https://api.binance.com", "https://data-api.binance.vision"};
    private static final String YAHOO = "https://query1.finance.yahoo.com";
    private static final String[] QUOTE_ASSETS = {"USDT", "THB", "USDC", "FDUSD", "BTC", "ETH", "BNB", "EUR", "TRY", "BRL", "JPY"};
    private static final long YAHOO_MIN_GAP = 60_000, YAHOO_BACKOFF = 20 * 60_000;
    private static final Map<String, String> PRESET = new HashMap<>();

    static {
        PRESET.put("^SET.BK", "ดัชนี SET");
        PRESET.put("^GSPC", "S&P 500");
        PRESET.put("^IXIC", "Nasdaq");
        PRESET.put("^DJI", "Dow Jones");
        PRESET.put("GC=F", "ทองคำ (Futures)");
        PRESET.put("SI=F", "เงิน (Futures)");
        PRESET.put("CL=F", "น้ำมันดิบ WTI (Futures)");
        PRESET.put("THB=X", "USD/THB");
    }

    private static Map<String, String> thaiNames;
    private static final Object REFRESH_LOCK = new Object(), THAI_LOCK = new Object();

    private Quotes() {}

    static final class HttpError extends IOException {
        final int code;
        final long retryAfterSec;

        HttpError(int code, long retryAfterSec) {
            super("HTTP " + code);
            this.code = code;
            this.retryAfterSec = retryAfterSec;
        }
    }

    static boolean isCrypto(String s) {
        if (s.startsWith("BN:")) return true;
        if (s.startsWith("YF:")) return false;
        if (!s.matches("[A-Z0-9]{5,20}")) return false;
        for (String q : QUOTE_ASSETS) if (s.endsWith(q) && s.length() > q.length() + 1) return true;
        return false;
    }

    /** The ticker as the data source knows it (without an optional bn:/yf: prefix). */
    static String code(String s) {
        return s.startsWith("BN:") || s.startsWith("YF:") ? s.substring(3) : s;
    }

    /** Shown in the widget: "PTT" for PTT.BK, "SET" for ^SET.BK. */
    static String label(String s) {
        String c = code(s);
        if (c.endsWith(".BK")) c = c.substring(0, c.length() - 3);
        return c.startsWith("^") ? c.substring(1) : c;
    }

    static String cryptoName(String code) {
        for (String q : QUOTE_ASSETS)
            if (code.endsWith(q) && code.length() > q.length()) return code.substring(0, code.length() - q.length()) + "/" + q;
        return code;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                long after = 0;
                try {
                    after = Long.parseLong(c.getHeaderField("Retry-After"));
                } catch (Exception ignored) {
                }
                throw new HttpError(code, after);
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    /** Tries the second Binance host only if the first is down or blocked in this region. */
    private static String binance(String path) throws IOException {
        IOException last = null;
        for (String host : BINANCE) {
            try {
                return get(host + path);
            } catch (HttpError e) {
                if (e.code < 500 && e.code != 403 && e.code != 451) throw e;
                last = e;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static Map<String, String> thai(Context c) {
        synchronized (THAI_LOCK) {
            return thaiLocked(c);
        }
    }

    private static Map<String, String> thaiLocked(Context c) {
        if (thaiNames == null) {
            thaiNames = new HashMap<>();
            try (InputStream in = c.getAssets().open("thai-stocks.json")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                JSONArray a = new JSONArray(out.toString("UTF-8"));
                for (int i = 0; i < a.length(); i++) {
                    JSONArray r = a.getJSONArray(i);
                    thaiNames.put(r.getString(0), r.getString(1));
                }
            } catch (Exception ignored) {
            }
        }
        return thaiNames;
    }

    /**
     * Refreshes every symbol in the list and stores the result. Safe to call from any background thread;
     * calls wait for each other. Unless {@code force}, a refresh within 5 s of the previous one is skipped.
     */
    static void refresh(Context c, boolean force) {
        synchronized (REFRESH_LOCK) {
            if (!force && System.currentTimeMillis() - Store.prefs(c).getLong("tried", 0) < 5_000) return;
            refreshLocked(c);
        }
    }

    private static void refreshLocked(Context c) {
        List<String> syms = Store.syms(c);
        List<String> crypto = new ArrayList<>(), yahoo = new ArrayList<>();
        for (String s : syms) (isCrypto(s) ? crypto : yahoo).add(s);

        JSONObject cache = Store.cache(c);
        Map<String, JSONObject> fresh = new ConcurrentHashMap<>();
        Map<String, String> errs = new ConcurrentHashMap<>();
        AtomicBoolean netFail = new AtomicBoolean();
        long now = System.currentTimeMillis();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        Future<List<Callable<Object>>> bn = crypto.isEmpty() ? null : pool.submit(() -> fetchBinance(crypto, fresh, errs, netFail));
        Future<?> yf = null;
        if (!yahoo.isEmpty()) {
            long quietUntil = Store.prefs(c).getLong("yquiet", 0), last = Store.prefs(c).getLong("ylast", 0);
            // a symbol never asked about (just added) is fetched even inside the one-minute gap
            JSONObject seen = Store.errors(c);
            boolean allCached = true;
            for (String s : yahoo) allCached &= cache.has(s) || seen.has(s);
            if (now < quietUntil) {
                String w = "Yahoo ขอให้รอ ใช้ราคาเดิมไปก่อน (ถึง " + hhmm(quietUntil) + ")";
                for (String s : yahoo) errs.put(s, w);
            } else if (now - last >= YAHOO_MIN_GAP || !allCached) {
                Store.prefs(c).edit().putLong("ylast", now).apply();
                yf = pool.submit(() -> fetchYahoo(c, yahoo, fresh, errs, netFail));
            }
        }
        // phase 1: prices from both sources; phase 2: Binance chart lines for the pairs that were found
        try {
            if (bn != null) pool.invokeAll(bn.get(20, TimeUnit.SECONDS), 15, TimeUnit.SECONDS);
            if (yf != null) yf.get(20, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // a source that timed out keeps its cached prices
        }
        pool.shutdownNow();

        JSONObject next = new JSONObject();
        JSONObject errOut = new JSONObject();
        for (String s : syms) {
            try {
                JSONObject q = fresh.get(s);
                if (q != null) synchronized (q) {
                    JSONObject old = cache.optJSONObject(s);
                    // keep yesterday's chart line when the market is closed and today's is empty
                    if (q.optJSONArray("s") == null && old != null && old.has("s")) {
                        q.put("s", old.get("s"));
                        q.put("b", old.opt("b"));
                    }
                    q.put("t", now);
                    next.put(s, new JSONObject(q.toString()));
                } else if (cache.has(s)) {
                    next.put(s, cache.get(s));
                }
                if (errs.containsKey(s)) errOut.put(s, errs.get(s));
            } catch (Exception ignored) {
            }
        }
        // header note when nothing new arrived: no connection, or Yahoo asked us to wait
        boolean got = !fresh.isEmpty();
        String note = got ? "" : netFail.get() ? "ออฟไลน์" : quietNow(c) ? "Yahoo ให้รอ" : "";
        Store.prefs(c).edit()
                .putString("cache", next.toString())
                .putString("errs", errOut.toString())
                .putString("note", note)
                .putLong("updated", got ? now : Store.updated(c))
                .putLong("tried", now)
                .commit();
    }

    static boolean quietNow(Context c) {
        return System.currentTimeMillis() < Store.prefs(c).getLong("yquiet", 0);
    }

    /**
     * Yahoo answered 429: ask nothing more for 20 minutes, or as long as its Retry-After says (up to an hour).
     * The widget and the chart screen share this, so neither keeps asking while the other is told to wait.
     */
    static long yahooBackoff(Context c, long retryAfterSec) {
        long until = System.currentTimeMillis() + Math.max(YAHOO_BACKOFF, Math.min(retryAfterSec, 3600L) * 1000L);
        Store.prefs(c).edit().putLong("yquiet", until).apply();
        return until;
    }

    /** Fills in prices and returns the chart-line requests still to run. */
    private static List<Callable<Object>> fetchBinance(List<String> syms, Map<String, JSONObject> fresh, Map<String, String> errs, AtomicBoolean netFail) {
        List<Callable<Object>> charts = new ArrayList<>();
        Map<String, JSONObject> tick = new HashMap<>();
        List<String> codes = new ArrayList<>();
        for (String s : syms) codes.add(code(s));
        try {
            JSONArray a = new JSONArray(binance("/api/v3/ticker/24hr?type=MINI&symbols=" + enc(new JSONArray(codes).toString())));
            for (int i = 0; i < a.length(); i++) tick.put(a.getJSONObject(i).getString("symbol"), a.getJSONObject(i));
        } catch (HttpError e) {
            if (e.code == 400) {
                // one unknown pair makes Binance reject the whole batch: ask one by one to find it
                for (String code : codes) {
                    try {
                        tick.put(code, new JSONObject(binance("/api/v3/ticker/24hr?type=MINI&symbol=" + enc(code))));
                    } catch (Exception ignored) {
                    }
                }
            } else {
                for (String s : syms) errs.put(s, "Binance ตอบ " + e.code);
                netFail.set(true);
                return charts;
            }
        } catch (Exception e) {
            for (String s : syms) errs.put(s, "ต่อ Binance ไม่ได้");
            netFail.set(true);
            return charts;
        }
        for (String s : syms) {
            JSONObject t = tick.get(code(s));
            if (t == null) {
                errs.put(s, "ไม่พบคู่เหรียญนี้ใน Binance");
                continue;
            }
            try {
                double p = Double.parseDouble(t.getString("lastPrice")), o = Double.parseDouble(t.getString("openPrice"));
                JSONObject q = new JSONObject();
                q.put("p", p);
                if (o > 0) {
                    q.put("pc", (p - o) / o * 100);
                    q.put("ch", p - o);
                }
                // 24 h high and low, and the volume in the coin itself (BTC for BTCTHB)
                q.put("h", Double.parseDouble(t.getString("highPrice")));
                q.put("l", Double.parseDouble(t.getString("lowPrice")));
                q.put("v", Double.parseDouble(t.getString("volume")));
                String pair = cryptoName(code(s));
                if (pair.contains("/")) q.put("vu", pair.substring(0, pair.indexOf('/')));
                q.put("d", -1);
                q.put("n", cryptoName(code(s)));
                q.put("b", o);
                fresh.put(s, q);
                charts.add(() -> {
                    // 24 hours of 15-minute closes for the chart line
                    JSONArray k = new JSONArray(binance("/api/v3/klines?interval=15m&limit=96&symbol=" + enc(code(s))));
                    JSONArray closes = new JSONArray();
                    for (int i = 0; i < k.length(); i++) closes.put(Double.parseDouble(k.getJSONArray(i).getString(4)));
                    synchronized (q) {
                        q.put("s", closes);
                    }
                    return null;
                });
            } catch (Exception e) {
                errs.put(s, "ข้อมูล Binance อ่านไม่ได้");
            }
        }
        return charts;
    }

    private static void fetchYahoo(Context c, List<String> syms, Map<String, JSONObject> fresh, Map<String, String> errs, AtomicBoolean netFail) {
        Map<String, String> th = thai(c);
        for (int from = 0; from < syms.size(); from += 15) {
            List<String> part = syms.subList(from, Math.min(syms.size(), from + 15));
            StringBuilder list = new StringBuilder();
            for (String s : part) list.append(list.length() > 0 ? "," : "").append(code(s));
            JSONArray results;
            try {
                // 5 days of 15-minute bars: the last trading session is always in there, even on weekends
                JSONObject j = new JSONObject(get(YAHOO + "/v7/finance/spark?range=5d&interval=15m&symbols=" + enc(list.toString())));
                results = j.getJSONObject("spark").getJSONArray("result");
            } catch (HttpError e) {
                if (e.code == 429) {
                    long until = yahooBackoff(c, e.retryAfterSec);
                    for (String s : syms) errs.put(s, "Yahoo ขอให้รอ ใช้ราคาเดิมไปก่อน (ถึง " + hhmm(until) + ")");
                    return;
                }
                for (String s : part) errs.put(s, "Yahoo ตอบ " + e.code);
                netFail.set(true);
                continue;
            } catch (Exception e) {
                for (String s : part) errs.put(s, "ต่อ Yahoo ไม่ได้");
                netFail.set(true);
                continue;
            }
            Map<String, JSONObject> byCode = new HashMap<>();
            for (int i = 0; i < results.length(); i++) {
                JSONObject r = results.optJSONObject(i);
                if (r != null) byCode.put(r.optString("symbol"), r);
            }
            for (String s : part) {
                JSONObject r = byCode.get(code(s));
                JSONArray resp = r == null ? null : r.optJSONArray("response");
                JSONObject x = resp == null || resp.length() == 0 ? null : resp.optJSONObject(0);
                JSONObject m = x == null ? null : x.optJSONObject("meta");
                if (m == null || !m.has("regularMarketPrice")) {
                    errs.put(s, "ไม่พบชื่อย่อนี้ใน Yahoo (หุ้นไทยต้องต่อท้าย .BK)");
                    continue;
                }
                try {
                    fresh.put(s, parseYahoo(s, x, m, th));
                } catch (Exception e) {
                    errs.put(s, "ข้อมูล Yahoo อ่านไม่ได้");
                }
            }
        }
    }

    private static JSONObject parseYahoo(String s, JSONObject x, JSONObject m, Map<String, String> th) throws Exception {
        double p = m.getDouble("regularMarketPrice");
        long gmt = m.optLong("gmtoffset", 0);
        JSONArray ts = x.optJSONArray("timestamp");
        JSONObject ind = x.optJSONObject("indicators");
        JSONArray quote = ind == null ? null : ind.optJSONArray("quote");
        JSONArray cl = quote == null || quote.length() == 0 ? null : quote.getJSONObject(0).optJSONArray("close");

        // closes of the last session (same exchange-local date as the last bar), and the last close before it
        JSONArray spark = new JSONArray();
        double prevFromSeries = Double.NaN;
        if (ts != null && cl != null && ts.length() > 0) {
            long lastDay = Math.floorDiv(ts.getLong(ts.length() - 1) + gmt, 86400);
            for (int i = 0; i < ts.length() && i < cl.length(); i++) {
                if (cl.isNull(i)) continue;
                double v = cl.getDouble(i);
                if (Math.floorDiv(ts.getLong(i) + gmt, 86400) == lastDay) spark.put(v);
                else prevFromSeries = v;
            }
        }
        double prev = m.has("previousClose") ? m.getDouble("previousClose") : prevFromSeries;

        String code = code(s);
        String name = th.get(code);
        if (name == null) name = PRESET.get(code);
        if (name == null) name = m.optString("shortName", m.optString("longName", ""));

        JSONObject q = new JSONObject();
        q.put("p", p);
        if (prev > 0) {
            q.put("pc", (p - prev) / prev * 100);
            q.put("ch", p - prev);
        }
        q.put("d", Math.max(0, Math.min(6, m.optInt("priceHint", 2))));
        // the session's high, low and volume (an index such as ^SET.BK reports no volume)
        if (m.optDouble("regularMarketDayHigh", 0) > 0) q.put("h", m.getDouble("regularMarketDayHigh"));
        if (m.optDouble("regularMarketDayLow", 0) > 0) q.put("l", m.getDouble("regularMarketDayLow"));
        if (m.optDouble("regularMarketVolume", 0) > 0) q.put("v", m.getDouble("regularMarketVolume"));
        q.put("n", name);
        if (spark.length() >= 2) {
            q.put("s", spark);
            if (prev > 0) q.put("b", prev);
        }
        return q;
    }

    static String hhmm(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(ms));
    }

    /** Same rules as the web chart: priceHint decimals for stocks; 2/4 decimals or 4 significant digits for crypto. */
    static String price(double v, int decimals) {
        if (Double.isNaN(v)) return "—";
        if (decimals >= 0) return String.format(Locale.US, "%,." + decimals + "f", v);
        if (v >= 100_000) return String.format(Locale.US, "%,.0f", v);
        if (v >= 100) return String.format(Locale.US, "%,.2f", v);
        if (v >= 1) return String.format(Locale.US, "%,.4f", v);
        return new java.math.BigDecimal(v).round(new java.math.MathContext(4)).toPlainString();
    }

    /** A change in price, signed, with as many decimals as the price itself shows. */
    static String change(double ch, double p, int decimals) {
        if (Double.isNaN(ch) || Double.isNaN(p)) return "";
        int d = decimals >= 0 ? decimals : p >= 100_000 ? 0 : p >= 100 ? 2 : p >= 1 ? 4
                : Math.min(10, 3 - (int) Math.floor(Math.log10(Math.abs(p))));
        return (ch >= 0 ? "+" : "-") + String.format(Locale.US, "%,." + d + "f", Math.abs(ch));
    }

    /** Volume in short form: 27.97M, 2.2B, 99.04. */
    static String compact(double v) {
        if (Double.isNaN(v)) return "";
        String[] units = {"", "K", "M", "B", "T"};
        int u = 0;
        while (v >= 1000 && u < units.length - 1) {
            v /= 1000;
            u++;
        }
        String s = String.format(Locale.US, "%.2f", v);
        if (s.contains(".")) s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s + units[u];
    }

    static String pct(double v) {
        if (Double.isNaN(v)) return "—";
        return (v >= 0 ? "+" : "") + String.format(Locale.US, "%.2f%%", v);
    }
}
