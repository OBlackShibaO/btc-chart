package local.pricewidget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Settings and the last fetched quotes, kept in SharedPreferences. */
final class Store {
    static final String DEFAULT_SYMS = "BTCUSDT\nBTCTHB\nETHUSDT\nSOLUSDT\n^SET.BK\nPTT.BK\nCPALL.BK\nAAPL\nNVDA\nGC=F";
    static final int MAX_SYMS = 20;
    private static final String VALID = "(BN:|YF:)?[A-Z0-9.\\-^=]{1,24}";

    private Store() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("pw", Context.MODE_PRIVATE);
    }

    static String symText(Context c) {
        return prefs(c).getString("syms", DEFAULT_SYMS);
    }

    static List<String> syms(Context c) {
        return parse(symText(c), null);
    }

    /** Splits the user's text into symbols; anything that can't be a ticker goes into {@code rejected}. */
    static List<String> parse(String text, List<String> rejected) {
        List<String> out = new ArrayList<>();
        for (String s : text.split("[\\s,;]+")) {
            s = s.trim().toUpperCase(Locale.ROOT);
            if (s.isEmpty() || out.contains(s)) continue;
            if (s.matches(VALID) && out.size() < MAX_SYMS) out.add(s);
            else if (rejected != null) rejected.add(s);
        }
        return out;
    }

    /** Minutes between background refreshes (Android's floor is 15). */
    static int interval(Context c) {
        return prefs(c).getInt("interval", 30);
    }

    /** Whether widget rows show the change in price, high, low and volume (more room per row). */
    static boolean detail(Context c) {
        return prefs(c).getBoolean("detail", true);
    }

    static void saveSettings(Context c, String text, int interval) {
        prefs(c).edit().putString("syms", text.trim()).putInt("interval", interval).apply();
    }

    static JSONObject json(Context c, String key) {
        try {
            return new JSONObject(prefs(c).getString(key, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /**
     * symbol -> {p price, pc change %, ch change in price, d decimals, n name, s spark closes, b spark baseline,
     * h high, l low, v volume, vu volume unit (crypto), t fetched ms}
     */
    static JSONObject cache(Context c) {
        return json(c, "cache");
    }

    /** symbol -> Thai error text from the last refresh. */
    static JSONObject errors(Context c) {
        return json(c, "errs");
    }

    static long updated(Context c) {
        return prefs(c).getLong("updated", 0);
    }

    /** True when the last update is older than the interval, or a symbol has never been fetched. */
    static boolean stale(Context c) {
        if (System.currentTimeMillis() - updated(c) > interval(c) * 60_000L - 60_000L) return true;
        JSONObject cache = cache(c), errs = errors(c);
        for (String s : syms(c)) if (!cache.has(s) && !errs.has(s)) return true;
        return false;
    }
}
