package io.github.liangjiahui01.moor;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.Toast;

import java.util.List;

/**
 * The beacon: a small ball over other apps (the "display over other apps" permission, no accessibility
 * service) that tells at a glance whether agents are at work or waiting for you, for when Moor is in the
 * background and notifications go unseen (do not disturb, a shade nobody opens). It is not a notification,
 * so do not disturb doesn't hide it; it shows whenever the screen is on and Moor isn't in front.
 *
 * Faint when nothing runs; the theme's accent with a turning arc and the count while agents work; amber,
 * pulsing, with the count (and a short buzz when it goes up) while some wait for you; a green flash when one
 * finishes. Counts: herdr's agents (polled from the session listing) plus Moor sessions waiting on Claude.
 * Tap: open the session that waits (else the session list). Drag: move it along either edge. Long press:
 * hide it for an hour, or until something new waits.
 *
 * To stay out of the way it rests half tucked into the screen edge and see-through (fainter still when
 * nothing runs); it slides out at full strength while something waits for you, while its tip shows, and for
 * a few seconds after a touch. The tip: a card beside it when a task finishes or asks for you, with the
 * session and what was said; a tap opens that session. Events that came while the screen was off show
 * (the latest) once it is back on.
 */
final class Beacon {
    private static final String TAG = "Beacon";
    private static final long POLL_MS = 5_000, HIDE_MS = 60 * 60_000L, DONE_FLASH_MS = 4_000, AWAKE_MS = 3_000,
        TIP_DONE_MS = 10_000, TIP_WAIT_MS = 30_000, TIP_STALE_MS = 30 * 60_000L;
    /** The share of the ball tucked past the screen edge while it rests. */
    private static final float TUCK = 0.4f;

    private final TermService svc;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;
    private Ball ball;
    private WindowManager.LayoutParams lp;
    /** Moor activities on screen: the ball stays away while the app itself is in front. */
    private int resumed;
    private int working, waiting, lastWaiting;
    private long doneUntil, hiddenUntil, awakeUntil;
    private boolean polling;
    private ValueAnimator slide;

    Beacon(TermService svc) {
        this.svc = svc;
        this.wm = svc.getSystemService(WindowManager.class);
        ((Application) svc.getApplicationContext()).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { resumed++; update(); }
            @Override public void onActivityPaused(Activity a) { resumed = Math.max(0, resumed - 1); main.postDelayed(Beacon.this::update, 300); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
        // Back from a locked or dark screen: the latest event that came meanwhile gets its tip now
        android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_SCREEN_ON);
        svc.registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                main.postDelayed(Beacon.this::update, 400);
            }
        }, f, android.os.Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_NOT_EXPORTED : 0);
    }

    static boolean enabled(Context c) {
        return Prefs.raw(c).getBoolean("beacon", false);
    }

    static boolean allowed(Context c) {
        return Settings.canDrawOverlays(c);
    }

    /** An event came in (attention, done, bell): look again now rather than at the next poll. */
    void onEvent(TermService.Event e) {
        if (e.kind.equals("done")) doneUntil = SystemClock.elapsedRealtime() + DONE_FLASH_MS;
        // Something new waits: a ball hidden by a long press comes back
        if (e.kind.equals("attention")) hiddenUntil = 0;
        if (e.kind.equals("attention") || e.kind.equals("done")) {
            // Several at once (a backlog after the screen was off): the latest, and how many more
            tipMore = tipEvent != null ? tipMore + 1 : 0;
            tipEvent = e;
            tipShownAt = 0;
        }
        update();
        main.removeCallbacks(poll);
        if (ball != null) main.post(poll);
    }

    /** Shows, hides or redraws the ball for the current state. */
    void update() {
        boolean want = enabled(svc) && allowed(svc) && resumed == 0 && !svc.foreground()
            && SystemClock.elapsedRealtime() >= hiddenUntil;
        if (!want) {
            remove();
            return;
        }
        if (ball == null) add();
        if (!polling) {
            polling = true;
            main.post(poll);
        }
        ball.redraw();
        showTip();
    }

    void destroy() {
        remove();
    }

    private boolean screenOn() {
        android.os.PowerManager pm = svc.getSystemService(android.os.PowerManager.class);
        return pm == null || pm.isInteractive();
    }

    // ---- resting and waking ----

    /** Out at full strength: something waits, the tip shows, or it was just touched. */
    private boolean awake() {
        return waiting > 0 || tip != null || SystemClock.elapsedRealtime() < awakeUntil;
    }

    private int targetX(boolean out) {
        int w = svc.getResources().getDisplayMetrics().widthPixels;
        boolean right = Prefs.raw(svc).getBoolean("beacon_right", true);
        int tuck = out ? -dp(6) : (int) (lp.width * TUCK);
        return right ? w - lp.width + tuck : -tuck;
    }

    /** Slides it out or back into the edge, and sets how see-through it is. */
    private void settle() {
        if (ball == null || ball.dragging()) return;
        boolean out = awake();
        float alpha = out ? 1f : working > 0 ? 0.6f : 0.35f;
        ball.animate().alpha(alpha).setDuration(250).start();
        int to = targetX(out);
        if (lp.x != to && (slide == null || !slide.isRunning())) {
            int from = lp.x;
            slide = ValueAnimator.ofInt(from, to);
            slide.setDuration(250);
            slide.addUpdateListener(a -> {
                if (ball == null) return;
                lp.x = (int) a.getAnimatedValue();
                try {
                    wm.updateViewLayout(ball, lp);
                } catch (Exception ignored) {
                }
                placeTip();
            });
            slide.start();
        }
        main.removeCallbacks(resettle);
        long left = awakeUntil - SystemClock.elapsedRealtime();
        if (left > 0) main.postDelayed(resettle, left + 50);
    }

    private final Runnable resettle = this::settle;

    private void wake() {
        awakeUntil = SystemClock.elapsedRealtime() + AWAKE_MS;
        settle();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (ball == null) {
                polling = false;
                return;
            }
            countMoor();
            // Nobody sees it with the screen off: no listing then (events still come in and count)
            android.os.PowerManager pm = svc.getSystemService(android.os.PowerManager.class);
            boolean on = pm == null || pm.isInteractive();
            if (on && svc.state() == TermService.State.CONNECTED) {
                svc.listSessions((r, err) -> {
                    if (r != null) count(r);
                    if (ball != null) ball.redraw();
                });
            } else {
                if (ball != null) ball.redraw();
            }
            main.postDelayed(this, POLL_MS);
        }
    };

    private int herdrWorking, herdrBlocked, moorWorking;
    /** The Moor session running herdr, where its waiting agents are. */
    private String herdrSession;

    private void count(Sessions.Listing r) {
        herdrWorking = Math.max(0, r.working);
        herdrBlocked = Math.max(0, r.blocked);
        // Claude running in Moor's own sessions (not inside herdr, which counts its own agents)
        int w = 0;
        herdrSession = null;
        for (Sessions.Info i : r.items) {
            if (herdrSession == null && i.command.startsWith("herdr")) herdrSession = i.name;
            if (i.command.contains("claude") && r.now - i.activity < 15 && svc.attentionFor(i.name) == null) w++;
        }
        moorWorking = w;
        countMoor();
    }

    private void countMoor() {
        working = herdrWorking + moorWorking;
        waiting = herdrBlocked + svc.waitingSessions().size();
        if (waiting > lastWaiting) {
            hiddenUntil = 0;
            buzz();
        }
        lastWaiting = waiting;
    }

    private void buzz() {
        try {
            Vibrator v = svc.getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[]{0, 40, 80, 40}, -1));
        } catch (Exception e) {
            Diag.w(TAG, "vibrate: " + e);
        }
    }

    // ---- the window ----

    private void add() {
        int size = dp(46);
        lp = new WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        ball = new Ball(svc);
        place();
        lp.x = targetX(false);
        ball.setAlpha(0.35f);
        try {
            wm.addView(ball, lp);
        } catch (Exception e) {
            Diag.w(TAG, "add: " + e);
            ball = null;
        }
    }

    private void remove() {
        hideTip(false);
        if (slide != null) slide.cancel();
        if (ball == null) return;
        ball.stop();
        try {
            wm.removeView(ball);
        } catch (Exception ignored) {
        }
        ball = null;
    }

    /** Against the remembered edge, at the remembered height (a share of the screen). */
    private void place() {
        int h = svc.getResources().getDisplayMetrics().heightPixels;
        float fy = Prefs.raw(svc).getFloat("beacon_y", 0.3f);
        lp.x = targetX(awake());
        lp.y = (int) (fy * (h - lp.height));
    }

    private void open() {
        open(target());
    }

    private void open(String target) {
        Intent i = new Intent(svc, TermActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (target != null) i.putExtra(TermService.EXTRA_SESSION, target);
        else i.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        try {
            svc.startActivity(i);
        } catch (Exception e) {
            Diag.w(TAG, "open: " + e);
        }
    }

    /** The session to open: the Moor session that has waited longest, else the one running herdr when herdr waits. */
    private String target() {
        List<TermService.Event> w = svc.waitingSessions();
        if (!w.isEmpty()) return w.get(0).session;
        if (herdrBlocked > 0) return herdrSession;
        return null;
    }

    // ---- the tip: a card beside the ball for a task that finished or asks for you ----

    private TermService.Event tipEvent;
    private int tipMore;
    private long tipShownAt;
    private TermService.Event tipFor;
    private int tipMoreShown;
    private View tip;
    private WindowManager.LayoutParams tipLp;
    private final Runnable tipTimeout = () -> hideTip(true);

    private void showTip() {
        TermService.Event e = tipEvent;
        if (e == null || ball == null || !screenOn()) return;
        long age = System.currentTimeMillis() - (e.ts < 100_000_000_000L ? e.ts * 1000 : e.ts);
        if (tipShownAt == 0 && age > TIP_STALE_MS) {
            tipEvent = null;
            return;
        }
        boolean wait = e.kind.equals("attention");
        // Already showing this one: leave it be (update() runs often)
        if (tip != null && tipFor == e && tipMoreShown == tipMore) return;
        tipFor = e;
        tipMoreShown = tipMore;
        if (tipShownAt == 0) tipShownAt = SystemClock.elapsedRealtime();
        if (tip != null) {
            try {
                wm.removeView(tip);
            } catch (Exception ignored) {
            }
        }
        tip = buildTip(e, wait);
        tipLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        tipLp.gravity = Gravity.TOP | Gravity.START;
        tip.measure(View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED);
        placeTip();
        try {
            wm.addView(tip, tipLp);
        } catch (Exception ex) {
            Diag.w(TAG, "tip: " + ex);
            tip = null;
            return;
        }
        tip.setAlpha(0f);
        tip.animate().alpha(1f).setDuration(200).start();
        settle();
        main.removeCallbacks(tipTimeout);
        long left = (wait ? TIP_WAIT_MS : TIP_DONE_MS) - (SystemClock.elapsedRealtime() - tipShownAt);
        main.postDelayed(tipTimeout, Math.max(1_000, left));
    }

    /** Beside the ball, on the screen's side of it, level with its middle. */
    private void placeTip() {
        if (tip == null || tipLp == null || lp == null) return;
        int w = svc.getResources().getDisplayMetrics().widthPixels;
        boolean right = Prefs.raw(svc).getBoolean("beacon_right", true);
        int tw = tip.getMeasuredWidth(), th = tip.getMeasuredHeight();
        int bx = targetX(true);
        tipLp.x = right ? Math.max(0, bx - tw) : Math.min(w - tw, bx + lp.width);
        tipLp.y = Math.max(0, lp.y + lp.height / 2 - th / 2);
        if (tip.isAttachedToWindow()) {
            try {
                wm.updateViewLayout(tip, tipLp);
            } catch (Exception ignored) {
            }
        }
    }

    /** gone: the tip was seen (timed out, closed, opened); else it waits to show again (the ball went away). */
    private void hideTip(boolean gone) {
        main.removeCallbacks(tipTimeout);
        if (gone) {
            tipEvent = null;
            tipMore = 0;
        }
        if (tip == null) return;
        View v = tip;
        tip = null;
        try {
            wm.removeView(v);
        } catch (Exception ignored) {
        }
        settle();
    }

    private View buildTip(TermService.Event e, boolean wait) {
        Theme t = Theme.get(svc);
        int color = wait ? t.amber : t.ok;
        android.widget.FrameLayout outer = new android.widget.FrameLayout(svc);
        // Room for the card's shadow inside the window
        outer.setPadding(dp(8), dp(8), dp(8), dp(8));
        android.widget.LinearLayout card = Ui.column(svc);
        card.setPadding(dp(12), dp(9), dp(6), dp(10));
        card.setBackground(Ui.outline(t.sheet, (color & 0x00ffffff) | 0x99000000, dp(1), dp(14)));
        card.setElevation(dp(6));
        android.widget.LinearLayout head = Ui.row(svc);
        head.addView(Ui.dot(svc, color, 7));
        String label = e.label();
        if (label.length() > 24) label = label.substring(0, 23) + "…";
        android.widget.TextView title = Ui.text(svc, svc.getString(wait ? R.string.beacon_tip_wait : R.string.beacon_tip_done, label),
            13, t.text, Ui.SEMIBOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(dp(7), 0, dp(6), 0);
        head.addView(title, new android.widget.LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.TextView close = Ui.text(svc, "✕", 13, t.faint, Ui.REGULAR);
        close.setPadding(dp(8), dp(2), dp(6), dp(2));
        close.setOnClickListener(v -> hideTip(true));
        head.addView(close);
        card.addView(head);
        String body = e.body.isEmpty() ? e.cwd : e.body;
        if (tipMore > 0) body = body + "\n" + svc.getString(R.string.beacon_tip_more, tipMore);
        android.widget.TextView text = Ui.text(svc, body, 12.5f, t.sub, Ui.REGULAR);
        text.setMaxLines(tipMore > 0 ? 3 : 2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setLineSpacing(dp(2), 1f);
        text.setPadding(dp(14), dp(5), dp(8), 0);
        card.addView(text);
        card.setOnClickListener(v -> {
            String target = "moor".equals(e.source) && !e.session.isEmpty() ? e.session : herdrSession;
            hideTip(true);
            open(target);
        });
        outer.addView(card, new android.widget.FrameLayout.LayoutParams(-2, -2));
        return outer;
    }

    private int dp(float v) {
        return Ui.dp(svc, v);
    }

    /** The ball itself: drawn, not built from views, so it can turn and pulse cheaply. */
    private final class Ball extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private ValueAnimator spin;
        private float angle, pulse = 1f;
        private float downX, downY;
        private int x0, y0;
        private boolean dragged, longDone;
        private final Runnable longPress = () -> {
            longDone = true;
            hiddenUntil = SystemClock.elapsedRealtime() + HIDE_MS;
            Toast.makeText(svc, R.string.beacon_hidden, Toast.LENGTH_LONG).show();
            update();
            main.postDelayed(Beacon.this::update, HIDE_MS + 500);
        };

        Ball(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeCap(Paint.Cap.ROUND);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Ui.face(c, Ui.SEMIBOLD));
            setContentDescription(c.getString(R.string.beacon_a11y));
        }

        void redraw() {
            boolean busy = waiting > 0 || working > 0;
            if (busy && spin == null) {
                spin = ValueAnimator.ofFloat(0f, 1f);
                spin.setDuration(1600);
                spin.setRepeatCount(ValueAnimator.INFINITE);
                spin.setInterpolator(new LinearInterpolator());
                spin.addUpdateListener(a -> {
                    float f = (float) a.getAnimatedValue();
                    angle = f * 360f;
                    pulse = 1f + 0.06f * (float) Math.sin(f * 2 * Math.PI);
                    invalidate();
                });
                spin.start();
            } else if (!busy) {
                stop();
            }
            invalidate();
            settle();
        }

        boolean dragging() {
            return dragged;
        }

        void stop() {
            if (spin != null) spin.cancel();
            spin = null;
            pulse = 1f;
        }

        @Override
        protected void onDraw(Canvas c) {
            Theme t = Theme.get(svc);
            float w = getWidth(), cx = w / 2f, cy = getHeight() / 2f;
            boolean done = SystemClock.elapsedRealtime() < doneUntil;
            float r = w / 2f - dp(3);
            float stroke = dp(2.5f);
            ring.setStrokeWidth(stroke);
            if (waiting > 0) {
                // Waiting for you: amber, breathing
                float rr = r * pulse;
                fill.setColor(t.amber);
                c.drawCircle(cx, cy, rr, fill);
                drawCount(c, waiting, Theme.contrast(t.amber, 0xffffffff) >= Theme.contrast(t.amber, 0xff000000)
                    ? 0xffffffff : 0xff1a1a1a, cx, cy, w);
            } else if (working > 0) {
                fill.setColor((t.sheet & 0x00ffffff) | 0xee000000);
                c.drawCircle(cx, cy, r, fill);
                ring.setColor((t.accent & 0x00ffffff) | 0x40000000);
                c.drawCircle(cx, cy, r - stroke / 2, ring);
                ring.setColor(done ? t.ok : t.accent);
                oval.set(cx - r + stroke / 2, cy - r + stroke / 2, cx + r - stroke / 2, cy + r - stroke / 2);
                c.drawArc(oval, angle - 90, 100, false, ring);
                drawCount(c, working, t.text, cx, cy, w);
            } else {
                // Nothing running: a faint dot that stays findable; green for a moment after one finished
                fill.setColor((t.sheet & 0x00ffffff) | (done ? 0xee000000 : 0x8c000000));
                c.drawCircle(cx, cy, r * 0.72f, fill);
                ring.setColor(done ? t.ok : (t.sub & 0x00ffffff) | 0x99000000);
                c.drawCircle(cx, cy, r * 0.72f - stroke / 2, ring);
                if (done) postInvalidateDelayed(DONE_FLASH_MS);
            }
        }

        private void drawCount(Canvas c, int n, int color, float cx, float cy, float w) {
            text.setColor(color);
            text.setTextSize(w * (n > 9 ? 0.36f : 0.42f));
            Paint.FontMetrics fm = text.getFontMetrics();
            c.drawText(n > 99 ? "99" : String.valueOf(n), cx, cy - (fm.ascent + fm.descent) / 2, text);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    x0 = lp.x;
                    y0 = lp.y;
                    dragged = false;
                    longDone = false;
                    if (slide != null) slide.cancel();
                    awakeUntil = SystemClock.elapsedRealtime() + AWAKE_MS;
                    animate().alpha(1f).setDuration(120).start();
                    main.postDelayed(longPress, 600);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (longDone) return true;
                    if (!dragged && Math.hypot(dx, dy) > dp(8)) {
                        dragged = true;
                        main.removeCallbacks(longPress);
                        hideTip(false);
                    }
                    if (dragged && ball != null) {
                        lp.x = (int) (x0 + dx);
                        lp.y = (int) (y0 + dy);
                        wm.updateViewLayout(this, lp);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longPress);
                    if (longDone) return true;
                    if (dragged) {
                        // Back against the nearer edge; remember which and how high
                        int w = svc.getResources().getDisplayMetrics().widthPixels;
                        int h = svc.getResources().getDisplayMetrics().heightPixels;
                        boolean right = lp.x + lp.width / 2 > w / 2;
                        float fy = Math.max(0f, Math.min(1f, lp.y / (float) Math.max(1, h - lp.height)));
                        Prefs.raw(svc).edit().putBoolean("beacon_right", right).putFloat("beacon_y", fy).apply();
                        dragged = false;
                        place();
                        if (ball != null) wm.updateViewLayout(this, lp);
                        wake();
                        showTip();
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        hideTip(true);
                        open();
                    } else {
                        wake();
                    }
                    return true;
            }
            return false;
        }
    }
}
