package local.pricewidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** The home-screen widget: a header with the update time and a refresh button, then one row per symbol. */
public class PriceWidget extends AppWidgetProvider {
    static final String ACTION_REFRESH = "local.pricewidget.REFRESH";
    static final int UP = 0xFF22AB94, DOWN = 0xFFF23645, FLAT = 0xFF787B86;
    /** Height of the header with the widget's padding (6 + 40 + 8). */
    static final int HEADER_DP = 54;

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        UpdateJob.schedule(c, false);
        for (int id : ids) m.updateAppWidget(id, build(c, m, id));
        if (Store.stale(c)) refreshAsync(c, goAsync());
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle options) {
        m.updateAppWidget(id, build(c, m, id));
    }

    @Override
    public void onEnabled(Context c) {
        UpdateJob.schedule(c, true);
    }

    @Override
    public void onDisabled(Context c) {
        UpdateJob.cancel(c);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        if (ACTION_REFRESH.equals(intent.getAction())) {
            // ignore taps within 10 s of the last fetch (refreshAsync also ignores one while a fetch is running)
            if (System.currentTimeMillis() - Store.prefs(c).getLong("tried", 0) < 10_000) return;
            refreshAsync(c, goAsync());
            return;
        }
        super.onReceive(c, intent);
    }

    private static final AtomicBoolean BUSY = new AtomicBoolean();

    private static void refreshAsync(Context c, PendingResult result) {
        if (!BUSY.compareAndSet(false, true)) {
            result.finish();
            return;
        }
        Context app = c.getApplicationContext();
        showBusy(app);
        new Thread(() -> {
            try {
                Quotes.refresh(app, true);
            } finally {
                BUSY.set(false);
                renderAll(app);
                result.finish();
            }
        }).start();
    }

    static int[] ids(Context c) {
        return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, PriceWidget.class));
    }

    static void renderAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int id : ids(c)) m.updateAppWidget(id, build(c, m, id));
    }

    private static void showBusy(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget);
        rv.setTextViewText(R.id.time, "กำลังอัปเดต…");
        for (int id : ids(c)) m.partiallyUpdateAppWidget(id, rv);
    }

    private static RemoteViews build(Context c, AppWidgetManager m, int id) {
        Bundle o = m.getAppWidgetOptions(id);
        // portrait size: min width and max height
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        return build(c, w > 0 ? w : 300, h > 0 ? h : 200);
    }

    /** Builds the widget for a size in dp. Also used by the app's preview. */
    static RemoteViews build(Context c, int widthDp, int heightDp) {
        String pkg = c.getPackageName();
        RemoteViews rv = new RemoteViews(pkg, R.layout.widget);

        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        rv.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        Intent refresh = new Intent(c, PriceWidget.class).setAction(ACTION_REFRESH);
        rv.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(c, 0, refresh,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));

        long updated = Store.updated(c);
        String time = updated == 0 ? "" : Quotes.hhmm(updated);
        String note = Store.prefs(c).getString("note", "");
        rv.setTextViewText(R.id.time, note.isEmpty() ? time : time.isEmpty() ? note : note + " · " + time);

        List<String> syms = Store.syms(c);
        JSONObject cache = Store.cache(c);
        boolean detail = Store.detail(c);
        int rowDp = rowDp(c, detail);
        int fit = Math.max(1, (heightDp - HEADER_DP) / rowDp);
        boolean showSpark = widthDp >= 250;

        rv.removeAllViews(R.id.rows);
        rv.setViewVisibility(R.id.empty, syms.isEmpty() ? View.VISIBLE : View.GONE);
        JSONObject errs = Store.errors(c);
        for (int i = 0; i < syms.size() && i < fit; i++) {
            String s = syms.get(i);
            rv.addView(R.id.rows, row(c, s, cache.optJSONObject(s), errs.optString(s, ""), showSpark, detail, rowDp));
        }
        return rv;
    }

    /**
     * Height of one row in dp. On Android 12+ it is set per row, from the text it holds and the phone's font size,
     * so large system text is not cut off; older versions use the height in widget_row.xml.
     */
    static int rowDp(Context c, boolean detail) {
        if (Build.VERSION.SDK_INT < 31) return 74;
        float scale = Math.max(1f, c.getResources().getConfiguration().fontScale);
        return Math.round((detail ? 64 : 46) * scale) + 10;
    }

    private static RemoteViews row(Context c, String sym, JSONObject q, String err, boolean showSpark, boolean detail, int rowDp) {
        RemoteViews r = new RemoteViews(c.getPackageName(), R.layout.widget_row);
        if (Build.VERSION.SDK_INT >= 31) r.setViewLayoutHeight(R.id.row, rowDp, TypedValue.COMPLEX_UNIT_DIP);
        r.setViewVisibility(R.id.detail, View.GONE);
        r.setTextViewText(R.id.sym, Quotes.label(sym));
        // each row opens its own chart; the intents differ by their data, so each gets its own PendingIntent
        r.setOnClickPendingIntent(R.id.row, PendingIntent.getActivity(c, 0, ChartActivity.intent(c, sym),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        if (q == null) {
            boolean notFound = err.startsWith("ไม่พบ");
            r.setTextViewText(R.id.name, err.isEmpty() ? "รอข้อมูล…" : notFound ? "ไม่พบชื่อย่อนี้" : "โหลดไม่ได้");
            if (notFound) r.setTextColor(R.id.name, DOWN);
            r.setTextViewText(R.id.price, "—");
            r.setTextViewText(R.id.chg, "");
            r.setViewVisibility(R.id.spark, showSpark ? View.INVISIBLE : View.GONE);
            return r;
        }
        double pc = q.optDouble("pc", Double.NaN);
        int color = Double.isNaN(pc) || pc == 0 ? FLAT : pc > 0 ? UP : DOWN;
        r.setTextViewText(R.id.name, q.optString("n", ""));
        double p = q.optDouble("p", Double.NaN);
        int d = q.optInt("d", -1);
        r.setTextViewText(R.id.price, Quotes.price(p, d));
        String ch = detail ? Quotes.change(q.optDouble("ch", Double.NaN), p, d) : "";
        r.setTextViewText(R.id.chg, ch.isEmpty() ? Quotes.pct(pc) : ch + "  " + Quotes.pct(pc));
        r.setTextColor(R.id.chg, color);
        if (detail) {
            String info = details(q, d);
            if (!info.isEmpty()) {
                r.setTextViewText(R.id.detail, info);
                r.setViewVisibility(R.id.detail, View.VISIBLE);
            }
        }
        Bitmap b = showSpark ? spark(c, q.optJSONArray("s"), q.optDouble("b", Double.NaN), color == FLAT ? UP : color) : null;
        if (b != null) r.setImageViewBitmap(R.id.spark, b);
        r.setViewVisibility(R.id.spark, b != null ? View.VISIBLE : showSpark ? View.INVISIBLE : View.GONE);
        return r;
    }

    /** "สูง 1,699,909 · ต่ำ 1,490,000 · วอลุ่ม 99.04 BTC": the day's (stocks) or 24 hours' (crypto) range and volume. */
    private static String details(JSONObject q, int d) {
        StringBuilder b = new StringBuilder();
        if (q.has("h")) b.append("สูง ").append(Quotes.price(q.optDouble("h"), d));
        if (q.has("l")) b.append(b.length() > 0 ? " · " : "").append("ต่ำ ").append(Quotes.price(q.optDouble("l"), d));
        if (q.optDouble("v", 0) > 0) {
            b.append(b.length() > 0 ? " · " : "").append("วอลุ่ม ").append(Quotes.compact(q.optDouble("v")));
            if (q.has("vu")) b.append(' ').append(q.optString("vu"));
        }
        return b.toString();
    }

    /** A small line chart with a soft fill, and a dotted line at the previous close (or 24 h open). */
    static Bitmap spark(Context c, JSONArray s, double base, int color) {
        if (s == null || s.length() < 2) return null;
        float d = c.getResources().getDisplayMetrics().density;
        int w = Math.round(64 * d), h = Math.round(28 * d);
        int n = s.length();
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double v = s.optDouble(i);
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        boolean showBase = !Double.isNaN(base) && base > 0;
        if (showBase) {
            min = Math.min(min, base);
            max = Math.max(max, base);
        }
        if (max - min < 1e-12) {
            max += 1;
            min -= 1;
        }
        float pad = 2 * d, cw = w - 2 * pad, ch = h - 2 * pad;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Path line = new Path();
        for (int i = 0; i < n; i++) {
            float x = pad + cw * i / (n - 1);
            float y = (float) (pad + (max - s.optDouble(i)) / (max - min) * ch);
            if (i == 0) line.moveTo(x, y);
            else line.lineTo(x, y);
        }
        Path fill = new Path(line);
        fill.lineTo(pad + cw, h);
        fill.lineTo(pad, h);
        fill.close();
        Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
        fp.setShader(new LinearGradient(0, 0, 0, h, (color & 0x00FFFFFF) | 0x40000000, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        cv.drawPath(fill, fp);
        if (showBase) {
            float y = (float) (pad + (max - base) / (max - min) * ch);
            Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
            bp.setColor(0x80787B86);
            bp.setStrokeWidth(d);
            bp.setPathEffect(new DashPathEffect(new float[]{2 * d, 2 * d}, 0));
            cv.drawLine(0, y, w, y, bp);
        }
        Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lp.setColor(color);
        lp.setStyle(Paint.Style.STROKE);
        lp.setStrokeWidth(1.5f * d);
        lp.setStrokeJoin(Paint.Join.ROUND);
        lp.setStrokeCap(Paint.Cap.ROUND);
        cv.drawPath(line, lp);
        return bmp;
    }
}
