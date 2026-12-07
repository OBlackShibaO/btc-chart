package local.pricewidget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Settings: which symbols to show and how often to refresh, with a live preview of the widget. */
public class MainActivity extends Activity {
    private static final int BG = 0xFF0F1115, CARD = 0xFF1A1D24, TEXT = 0xFFD1D4DC, MUTED = 0xFF787B86, ACCENT = 0xFFF7931A;
    private static final int[] INTERVALS = {15, 30, 60};
    private static final String[] INTERVAL_LABELS = {"15 นาที", "30 นาที", "1 ชั่วโมง"};

    private FrameLayout preview;
    private EditText input;
    private RadioGroup interval;
    private TextView status;
    private Button save;
    private boolean busy;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        col.setPadding(p, p, p, p);
        scroll.addView(col);

        col.addView(text("ราคาตลาด", 24, TEXT, true));
        TextView sub = text("Widget ราคาคริปโตและหุ้นบนหน้าจอโฮม", 14, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(16));
        col.addView(sub);

        preview = new FrameLayout(this);
        col.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button pin = button("เพิ่ม widget ลงหน้าจอโฮม", false);
        pin.setOnClickListener(v -> pinWidget());
        col.addView(pin, spaced(12));

        col.addView(label("รายการ (บรรทัดละตัว เรียงตามที่จะแสดง)"), spaced(24));
        input = new EditText(this);
        input.setText(Store.symText(this));
        input.setTextColor(Color.WHITE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setTypeface(Typeface.MONOSPACE);
        input.setMinLines(5);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setBackground(round(CARD, 12));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        col.addView(input, spaced(8));
        TextView help = text("คริปโต: คู่เหรียญ Binance เช่น BTCUSDT, BTCTHB (เงินบาท), ETHUSDT\n"
                + "หุ้นไทย: ต่อท้าย .BK เช่น PTT.BK, KBANK.BK\n"
                + "ดัชนี SET: ^SET.BK · หุ้นสหรัฐฯ: AAPL · ทองคำ: GC=F · ดอลลาร์/บาท: THB=X", 13, MUTED, false);
        help.setPadding(0, dp(8), 0, 0);
        col.addView(help);

        col.addView(label("อัปเดตเบื้องหลังทุก"), spaced(24));
        interval = new RadioGroup(this);
        interval.setOrientation(RadioGroup.HORIZONTAL);
        int cur = Store.interval(this);
        for (int i = 0; i < INTERVALS.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(INTERVALS[i]);
            rb.setText(INTERVAL_LABELS[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            rb.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            rb.setPadding(0, 0, dp(16), 0);
            interval.addView(rb);
            if (INTERVALS[i] == cur) rb.setChecked(true);
        }
        col.addView(interval, spaced(4));

        col.addView(label("รูปแบบ widget"), spaced(24));
        Switch detail = new Switch(this);
        detail.setText("แสดงรายละเอียด: ส่วนต่างราคา สูงสุด ต่ำสุด วอลุ่ม");
        detail.setTextColor(TEXT);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        int[][] states = {{android.R.attr.state_checked}, {}};
        detail.setThumbTintList(new android.content.res.ColorStateList(states, new int[]{ACCENT, 0xFFB0B3B8}));
        detail.setTrackTintList(new android.content.res.ColorStateList(states, new int[]{0x80F7931A, 0xFF3A3F47}));
        detail.setChecked(Store.detail(this));
        // applies at once, no save needed: it changes only how the rows are drawn
        detail.setOnCheckedChangeListener((v, on) -> {
            Store.prefs(this).edit().putBoolean("detail", on).apply();
            PriceWidget.renderAll(getApplicationContext());
            showPreview();
        });
        col.addView(detail, spaced(4));
        col.addView(text("ปิดไว้แถวจะเตี้ยลง และเห็นได้หลายตัวขึ้นในขนาด widget เท่าเดิม", 13, MUTED, false));

        save = button("บันทึกและอัปเดตตอนนี้", true);
        save.setOnClickListener(v -> saveAndRefresh());
        col.addView(save, spaced(20));

        status = text("", 13, MUTED, false);
        col.addView(status, spaced(12));

        TextView note = text("• แตะชื่อใน widget เพื่อเปิดกราฟเต็มของตัวนั้น แตะหัว widget เพื่อกลับมาหน้านี้\n"
                + "• อยากเห็นหลายตัวขึ้น: กดค้างที่ widget บนหน้าจอโฮม แล้วลากขอบให้สูงขึ้น\n"
                + "• Android ให้อัปเดตเบื้องหลังได้ถี่สุดทุก 15 นาที แตะ ⟳ บน widget เพื่ออัปเดตทันที\n"
                + "• ถ้า widget ไม่อัปเดตเอง: ตั้งค่า > แบตเตอรี่ > จำกัดการใช้งานในเบื้องหลัง > "
                + "แอปที่ไม่เคยเข้าสู่โหมดสลีป > เพิ่ม \"ราคาตลาด\"\n"
                + "• คริปโตจาก Binance · หุ้นจาก Yahoo Finance (อาจช้า 15–20 นาที) · ไม่ใช่คำแนะนำการลงทุน", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1);
        col.addView(note, spaced(20));

        // the app draws under the status and navigation bars (Android 15+), so pad by their size
        scroll.setOnApplyWindowInsetsListener((v, ins) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = b.top;
                bottom = b.bottom;
            } else {
                top = ins.getSystemWindowInsetTop();
                bottom = ins.getSystemWindowInsetBottom();
            }
            v.setPadding(0, top, 0, bottom);
            return ins;
        });
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showPreview();
        showStatus();
        if (Store.stale(this)) refresh(false);
    }

    private void saveAndRefresh() {
        List<String> rejected = new ArrayList<>();
        List<String> syms = Store.parse(input.getText().toString(), rejected);
        if (syms.isEmpty()) {
            Toast.makeText(this, "ใส่อย่างน้อย 1 รายการ", Toast.LENGTH_SHORT).show();
            return;
        }
        int minutes = 30;
        View checked = interval.findViewById(interval.getCheckedRadioButtonId());
        if (checked != null) minutes = (Integer) checked.getTag();
        Store.saveSettings(this, String.join("\n", syms), minutes);
        input.setText(Store.symText(this));
        UpdateJob.schedule(this, true);
        if (!rejected.isEmpty())
            Toast.makeText(this, "ข้ามรายการที่ไม่ใช่ชื่อย่อ: " + String.join(", ", rejected), Toast.LENGTH_LONG).show();
        showPreview();
        refresh(true);
    }

    private void refresh(boolean force) {
        if (busy) return;
        busy = true;
        save.setEnabled(false);
        status.setText("กำลังอัปเดต…");
        new Thread(() -> {
            Quotes.refresh(getApplicationContext(), force);
            PriceWidget.renderAll(getApplicationContext());
            runOnUiThread(() -> {
                busy = false;
                save.setEnabled(true);
                showPreview();
                showStatus();
            });
        }).start();
    }

    private void showPreview() {
        int n = Math.max(1, Math.min(Store.syms(this).size(), 6));
        int widthDp = (int) (getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density) - 40;
        int heightDp = PriceWidget.HEADER_DP + PriceWidget.rowDp(this, Store.detail(this)) * n + 8;
        try {
            RemoteViews rv = PriceWidget.build(this, widthDp, heightDp);
            View v = rv.apply(this, preview);
            preview.removeAllViews();
            preview.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
        } catch (Exception e) {
            preview.removeAllViews();
        }
    }

    private void showStatus() {
        long updated = Store.updated(this);
        StringBuilder sb = new StringBuilder(updated == 0 ? "ยังไม่เคยอัปเดต"
                : "อัปเดตล่าสุด " + new java.text.SimpleDateFormat("d MMM HH:mm:ss", new java.util.Locale("th", "TH")).format(new java.util.Date(updated)));
        if (PriceWidget.ids(this).length == 0) sb.append("\nยังไม่มี widget บนหน้าจอโฮม");
        JSONObject errs = Store.errors(this);
        for (Iterator<String> it = errs.keys(); it.hasNext(); ) {
            String k = it.next();
            sb.append("\n⚠ ").append(k).append(": ").append(errs.optString(k));
        }
        status.setText(sb);
    }

    private void pinWidget() {
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m != null && m.isRequestPinAppWidgetSupported()) {
            m.requestPinAppWidget(new ComponentName(this, PriceWidget.class), null, null);
        } else {
            Toast.makeText(this, "กดค้างที่หน้าจอโฮม > วิดเจ็ต > ราคาตลาด", Toast.LENGTH_LONG).show();
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView label(String s) {
        return text(s, 14, TEXT, true);
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(primary ? Color.BLACK : TEXT);
        b.setBackground(round(primary ? ACCENT : CARD, 24));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(48));
        return b;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private LinearLayout.LayoutParams spaced(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }
}
