package io.github.liangjiahui01.moor;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Picks the dark or the light theme: a sample terminal on top shows the one tapped, the list below holds the
 * themes of that kind (dark backgrounds for dark), with a search box. A tap applies it at once.
 */
public class ThemePicker extends Activity {
    /** Boolean extra: pick the dark theme (else the light one). */
    static final String EXTRA_DARK = "dark";

    private Theme t;
    private boolean forDark;
    private String chosen;
    private TextView sample;
    private final List<Theme.Palette> shown = new ArrayList<>();
    private BaseAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        t = Theme.get(this);
        forDark = getIntent().getBooleanExtra(EXTRA_DARK, true);
        chosen = Theme.chosen(this, forDark);
        getWindow().setStatusBarColor(t.bg);
        getWindow().setNavigationBarColor(t.bg);
        getWindow().getDecorView().setSystemUiVisibility(t.dark ? 0
            : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(t.bg);
        LinearLayout bar = Ui.row(this);
        bar.setPadding(dp(4), 0, dp(16), 0);
        bar.addView(Ui.iconButton(this, t, R.drawable.ic_back, t.sub, getString(R.string.a11y_back), v -> finish()));
        bar.addView(Ui.text(this, getString(forDark ? R.string.t_theme_dark_pick : R.string.t_theme_light_pick),
            18, t.text, Ui.SEMIBOLD));
        root.addView(bar, Ui.lp(-1, dp(56)));

        LinearLayout body = Ui.column(this);
        body.setPadding(dp(16), 0, dp(16), 0);
        sample = Ui.monoText(this, "", 12.5f, 0);
        sample.setLineSpacing(dp(3), 1f);
        sample.setPadding(dp(16), dp(14), dp(16), dp(14));
        body.addView(sample, new LinearLayout.LayoutParams(-1, -2));

        EditText search = NewSessionSheet.field(this, t, "", getString(R.string.t_theme_search));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(46));
        slp.setMargins(0, dp(12), 0, dp(6));
        body.addView(search, slp);
        root.addView(body);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setPadding(dp(10), 0, dp(10), dp(24));
        list.setClipToPadding(false);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int i) { return shown.get(i); }
            @Override public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View old, ViewGroup parent) {
                return row(shown.get(i));
            }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { filter(e.toString()); }
        });
        filter("");
        showSample(Theme.find(this, chosen));
        // Open at the current one
        for (int i = 0; i < shown.size(); i++) {
            if (shown.get(i).name.equals(chosen)) {
                list.setSelection(Math.max(0, i - 2));
                break;
            }
        }
    }

    private void filter(String q) {
        String needle = q.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Theme.Palette p : Theme.all(this)) {
            if (p.dark() != forDark) continue;
            if (!needle.isEmpty() && !p.name.toLowerCase(Locale.ROOT).contains(needle)) continue;
            shown.add(p);
        }
        adapter.notifyDataSetChanged();
    }

    private View row(Theme.Palette p) {
        boolean on = p.name.equals(chosen);
        LinearLayout r = Ui.row(this);
        r.setPadding(dp(10), dp(8), dp(10), dp(8));
        r.setBackground(Ui.pressable(t, on ? Ui.round(t.accentSoft, dp(12)) : null, dp(12)));

        // A swatch: the background with "Aa" in the text color and six of its colors
        LinearLayout sw = Ui.row(this);
        sw.setPadding(dp(10), 0, dp(10), 0);
        sw.setBackground(Ui.outline(p.bg, t.line, dp(1), dp(8)));
        TextView aa = Ui.monoText(this, "Aa", 13, p.fg);
        sw.addView(aa);
        for (int i = 1; i <= 6; i++) {
            View d = Ui.dot(this, p.ansi[i], 7);
            ((LinearLayout.LayoutParams) d.getLayoutParams()).leftMargin = dp(i == 1 ? 8 : 3);
            sw.addView(d);
        }
        r.addView(sw, Ui.lp(-2, dp(34)));

        TextView name = Ui.oneLine(Ui.text(this, p.name, 15, on ? t.accent : t.text, on ? Ui.SEMIBOLD : Ui.REGULAR),
            TextUtils.TruncateAt.END);
        name.setPadding(dp(14), 0, dp(8), 0);
        r.addView(name, Ui.weight(1));
        if (on) r.addView(Ui.text(this, "✓", 16, t.accent, Ui.SEMIBOLD));
        r.setOnClickListener(v -> choose(p));
        return r;
    }

    private void choose(Theme.Palette p) {
        chosen = p.name;
        Prefs.put(this, forDark ? "theme_dark" : "theme_light", p.name);
        showSample(p);
        adapter.notifyDataSetChanged();
    }

    /** A few lines of a shell and Claude Code, in the theme's own colors. */
    private void showSample(Theme.Palette p) {
        if (p == null) return;
        sample.setBackground(Ui.outline(p.bg, t.line, dp(1), dp(14)));
        SpannableStringBuilder b = new SpannableStringBuilder();
        put(b, "~/moor", p.ansi[4], true);
        put(b, " on ", p.fg, false);
        put(b, "main", p.ansi[5], true);
        put(b, " ❯ ", p.ansi[2], true);
        put(b, "git status\n", p.fg, false);
        put(b, "  modified:   ", p.ansi[1], false);
        put(b, "Theme.java\n", p.fg, false);
        put(b, "  new file:   ", p.ansi[2], false);
        put(b, "ThemePicker.java\n", p.fg, false);
        put(b, "⏺ ", p.ansi[2], false);
        put(b, "Update", p.fg, true);
        put(b, "(Theme.java)\n", p.ansi[8], false);
        put(b, "  ⎿ ", p.ansi[8], false);
        put(b, "+12 ", p.ansi[2], false);
        put(b, "-3 ", p.ansi[1], false);
        put(b, "warning ", p.ansi[3], false);
        put(b, "info", p.ansi[6], false);
        put(b, " ▌", p.cursor, false);
        sample.setText(b);
    }

    private static void put(SpannableStringBuilder b, String s, int color, boolean bold) {
        int at = b.length();
        b.append(s);
        b.setSpan(new ForegroundColorSpan(color), at, b.length(), 0);
        if (bold) b.setSpan(new StyleSpan(Typeface.BOLD), at, b.length(), 0);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
