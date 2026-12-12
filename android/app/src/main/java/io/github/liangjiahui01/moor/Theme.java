package io.github.liangjiahui01.moor;

import android.content.Context;
import android.content.res.Configuration;

import com.termux.terminal.TerminalColors;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * Colors come from a terminal theme: the 485 themes Ghostty-based apps bundle (assets/themes/themes.tsv,
 * built by scripts/gen-themes.py), the same names as in Ghostty. One theme for dark and one for light, as
 * Ghostty's `theme = light:X,dark:Y`; "system" follows the phone's dark mode. The app's own colors are
 * worked out from the theme, so the bars and sheets match the terminal. Catppuccin Mocha and Latte, the
 * defaults, keep their hand-tuned app colors.
 */
final class Theme {
    static final String DEFAULT_DARK = "Catppuccin Mocha", DEFAULT_LIGHT = "Catppuccin Latte";

    /** A terminal theme as bundled: background, text, cursor, selection and the 16 ANSI colors. */
    static final class Palette {
        final String name;
        final int bg, fg, cursor, selection;
        final int[] ansi;

        Palette(String name, int bg, int fg, int cursor, int selection, int[] ansi) {
            this.name = name;
            this.bg = bg;
            this.fg = fg;
            this.cursor = cursor;
            this.selection = selection;
            this.ansi = ansi;
        }

        boolean dark() {
            return lum(bg) < 0.4;
        }
    }

    final boolean dark;
    /** The theme's name: a change of it means the screens have to be rebuilt. */
    final String name;
    final Palette palette;
    final int bg, surface, well, line, divider, text, sub, faint, accent, onAccent, accentSoft, ok,
        amber, amberBg, amberLine, red, key, keyBar, chip, sheet, scrim;

    private Theme(Palette p) {
        palette = p;
        name = p.name;
        dark = p.dark();
        if (p.name.equals(DEFAULT_DARK)) {
            bg = 0xff1e1e2e; surface = 0xff27283a; well = 0xff181825; line = 0xff313244; divider = 0xff2a2b3c;
            text = 0xffcdd6f4; sub = 0xffa6adc8; faint = 0xff9399b2;
            accent = 0xffcba6f7; onAccent = 0xff11111b; accentSoft = 0xff2e2a42; ok = 0xffa6e3a1;
            amber = 0xfff9e2af; amberBg = 0xff29283a; amberLine = 0xff5b5446; red = 0xfff38ba8;
            key = 0xff2a2b3c; keyBar = 0xff181825; chip = 0xff313244; sheet = 0xff181825; scrim = 0x9e11111b;
        } else if (p.name.equals(DEFAULT_LIGHT)) {
            bg = 0xffeff1f5; surface = 0xffffffff; well = 0xffe6e9ef; line = 0xffccd0da; divider = 0xffdce0e8;
            text = 0xff4c4f69; sub = 0xff5c5f77; faint = 0xff6c6f85;
            accent = 0xff8839ef; onAccent = 0xffffffff; accentSoft = 0xffefe6fd; ok = 0xff40a02b;
            amber = 0xffb86b0a; amberBg = 0xfffdf3e3; amberLine = 0xfff0d4a2; red = 0xffd20f39;
            key = 0xffffffff; keyBar = 0xffe6e9ef; chip = 0xffdce0e8; sheet = 0xffeff1f5; scrim = 0x66000000;
        } else {
            int b = p.bg, black = 0xff000000, white = 0xffffffff;
            // The app's text stays readable even where a theme's own text is dim on its background
            int f = readable(p.fg, b, 4.5);
            bg = b;
            text = f;
            accent = pickAccent(p);
            ok = clearer(b, p.ansi[2], p.ansi[10]);
            amber = clearer(b, p.ansi[3], p.ansi[11]);
            red = clearer(b, p.ansi[1], p.ansi[9]);
            onAccent = contrast(accent, white) >= contrast(accent, black) ? white : mix(black, b, 0.15);
            if (dark) {
                // Bars and sheets sit a shade darker than the terminal; on a black one (nothing darker), a
                // shade lighter, and the keys and cards on them lighter again
                int darker = mix(b, black, 0.22);
                boolean lifted = contrast(darker, b) < 1.08;
                well = lifted ? mix(b, f, 0.07) : darker;
                surface = mix(b, f, lifted ? 0.1 : 0.05); line = mix(b, f, lifted ? 0.2 : 0.14);
                divider = mix(b, f, lifted ? 0.13 : 0.08);
                sub = readable(mix(f, b, 0.22), b, 4.5); faint = readable(mix(f, b, 0.38), b, 3);
                accentSoft = mix(b, accent, 0.16);
                amberBg = mix(b, amber, 0.08); amberLine = mix(b, amber, 0.35);
                key = mix(b, f, lifted ? 0.16 : 0.08); keyBar = well; chip = line; sheet = well;
                scrim = (well & 0x00ffffff) | 0x9e000000;
            } else {
                surface = mix(b, white, 0.75); well = mix(b, f, 0.06); line = mix(b, f, 0.18); divider = mix(b, f, 0.11);
                sub = readable(mix(f, b, 0.15), b, 4.5); faint = readable(mix(f, b, 0.3), b, 3);
                accentSoft = mix(b, accent, 0.1);
                amberBg = mix(b, amber, 0.1); amberLine = mix(b, amber, 0.4);
                key = surface; keyBar = well; chip = divider; sheet = b;
                scrim = 0x66000000;
            }
        }
    }

    private static Theme cached;

    static Theme get(Context c) {
        Palette p = current(c);
        if (cached == null || cached.palette != p) cached = new Theme(p);
        return cached;
    }

    /** Whether the dark theme is the one in use now (the setting, or the phone's dark mode). */
    static boolean darkNow(Context c) {
        String mode = Prefs.load(c).theme;
        boolean night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        return mode.equals("dark") || (mode.equals("system") && night);
    }

    /** The theme chosen for dark or light. */
    static String chosen(Context c, boolean dark) {
        String n = Prefs.raw(c).getString(dark ? "theme_dark" : "theme_light", "");
        return find(c, n) != null ? n : dark ? DEFAULT_DARK : DEFAULT_LIGHT;
    }

    private static Palette current(Context c) {
        boolean d = darkNow(c);
        Palette p = find(c, chosen(c, d));
        return p != null ? p : find(c, d ? DEFAULT_DARK : DEFAULT_LIGHT);
    }

    // ---- the bundled themes ----

    private static List<Palette> all;

    static synchronized List<Palette> all(Context c) {
        if (all != null) return all;
        List<Palette> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
            c.getAssets().open("themes/themes.tsv"), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] f = l.split("\t");
                if (f.length < 6) continue;
                String[] a = f[5].split(",");
                if (a.length < 16) continue;
                int[] ansi = new int[16];
                for (int i = 0; i < 16; i++) ansi[i] = hex(a[i]);
                out.add(new Palette(f[0], hex(f[1]), hex(f[2]), hex(f[3]), hex(f[4]), ansi));
            }
        } catch (Exception e) {
            Diag.w("Theme", "themes: " + e);
        }
        all = Collections.unmodifiableList(out);
        return all;
    }

    static Palette find(Context c, String name) {
        for (Palette p : all(c)) if (p.name.equals(name)) return p;
        return null;
    }

    /** The terminal takes the theme's colors. Callers reset the emulator's colors afterwards. */
    void applyTerminalColors() {
        Properties p = new Properties();
        for (int i = 0; i < 16; i++) p.put("color" + i, css(palette.ansi[i]));
        p.put("foreground", css(palette.fg));
        p.put("background", css(palette.bg));
        p.put("cursor", css(palette.cursor));
        TerminalColors.COLOR_SCHEME.updateWith(p);
    }

    int terminalBg() { return palette.bg; }

    // ---- color arithmetic ----

    /** The theme's most colorful blue, magenta or cyan that stands out from the background. */
    private static int pickAccent(Palette p) {
        int best = p.ansi[4];
        double score = -1;
        for (int i : new int[]{5, 4, 13, 12, 6, 14}) {
            int c = p.ansi[i];
            double s = saturation(c) * Math.min(contrast(c, p.bg), 4.5);
            if (s > score) {
                score = s;
                best = c;
            }
        }
        return best;
    }

    /** The color, moved toward white (or black on a light background) until it reads on the background. */
    private static int readable(int c, int bg, double min) {
        int to = lum(bg) < 0.4 ? 0xffffffff : 0xff000000;
        for (double t = 0; t <= 1.0; t += 0.1) {
            int m = mix(c, to, t);
            if (contrast(m, bg) >= min) return m;
        }
        return to;
    }

    /** Of a color and its bright twin, the one easier to read on the background. */
    private static int clearer(int bg, int a, int b) {
        return contrast(a, bg) >= contrast(b, bg) ? a : b;
    }

    static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return 0xff000000 | (r << 16) | (g << 8) | bl;
    }

    static double lum(int c) {
        return 0.2126 * lin((c >> 16) & 255) + 0.7152 * lin((c >> 8) & 255) + 0.0722 * lin(c & 255);
    }

    private static double lin(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    static double contrast(int a, int b) {
        double x = lum(a), y = lum(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double saturation(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        return max == 0 ? 0 : (max - min) / (double) max;
    }

    private static int hex(String s) {
        return 0xff000000 | Integer.parseInt(s.trim(), 16);
    }

    private static String css(int c) {
        return String.format("#%06x", c & 0xffffff);
    }
}
