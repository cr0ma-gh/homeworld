package org.homeworld.gok;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Native replacements for the in-game managers (Build, Research, Launch).
 *
 * The engine publishes a JSON snapshot of the open manager (see gok_ui.c);
 * this class draws it with Android views at the device's own resolution and
 * sends the player's choices back as short text actions. The original
 * 640x480 screens keep running underneath, hidden, so game rules, tutorial
 * locks and multiplayer sync are exactly the engine's.
 */
final class ManagerPanels {

    interface Bridge {
        String state();
        void action(String a);
        int[] cpPreview();
    }

    /* palette shared with the HUD */
    private static final int C_TEXT      = 0xFFCFE7EA;
    private static final int C_BRIGHT    = 0xFFF2F6F7;
    private static final int C_MUTED     = 0xFF9FB8BD;
    private static final int C_DIM       = 0xFF6F868B;
    private static final int C_CYAN      = 0xFF5FD3DE;
    private static final int C_LINE      = 0xFF2D6B74;
    private static final int C_FRAME     = 0xFF1E4A52;
    private static final int C_PANEL     = 0xE6061016;
    private static final int C_CELL      = 0xB3040A0E;
    private static final int C_SEL_FILL  = 0x295FD3DE;
    private static final int C_RED       = 0xFFE5533D;
    private static final int C_AMBER     = 0xFFE0A93B;
    private static final int C_GREEN     = 0xFF4CCB5A;
    private static final int C_GREEN_INK = 0xFF04120A;
    private static final int C_BACKDROP  = 0xFF030810;   /* opaque: the engine screen must not ghost */

    private final Context ctx;
    private final ViewGroup parent;
    private final Bridge bridge;
    private final float unit;            /* px per design dp */

    private FrameLayout root;            /* full-screen, swallows touches */
    private FrameLayout hole;            /* see-through window for the engine's 3D ship preview */
    private String holeKey = "";
    private int launchView = -1;
    private TextView title;
    private TextView ruText;
    private LinearLayout sources;        /* factory / carrier chips */
    private FrameLayout body;

    private String screen = "none";
    private String last = "";
    private String sourcesKey = "";
    private String listKey = "";

    /* build */
    private LinearLayout buildList;
    private final List<BuildRow> buildRows = new ArrayList<BuildRow>();
    private TextView buildTotal;
    private TextView buildGo;
    private TextView detailName, detailInfo;
    private TextView detailPause, detailCancel;
    private int detailIndex = -1;

    /* research */
    private LinearLayout labList, techList;
    private final List<LabRow> labRows = new ArrayList<LabRow>();
    private final List<TechRow> techRows = new ArrayList<TechRow>();
    private TextView infoName, infoText, researchGo;
    private int infoTech = -1;

    /* launch */
    private LinearLayout launchList;
    private final List<LaunchRow> launchRows = new ArrayList<LaunchRow>();
    private Bar fighterBar, corvetteBar;
    private TextView autoToggle;
    private boolean autoOn;

    ManagerPanels(Context ctx, ViewGroup parent, float unit, Bridge bridge) {
        this.ctx = ctx;
        this.parent = parent;
        this.unit = unit;
        this.bridge = bridge;
        fe = new FeNative(ctx, unit, new FeNative.Sender() {
            @Override public void send(String a) { bridge.action(a); }
        });
        fe.setPreviewSource(new FeNative.PreviewSource() {
            @Override public int[] pixels() { return bridge.cpPreview(); }
        });
        fe.setVisibility(View.GONE);
        parent.addView(fe, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private final FeNative fe;

    private boolean isManager() {
        return "build".equals(screen) || "research".equals(screen) || "launch".equals(screen);
    }

    boolean isOpen() { return !"none".equals(screen); }

    /* ------------------------------------------------------------------ */
    /*  Toolkit                                                            */
    /* ------------------------------------------------------------------ */

    private int dp(float v) { return Math.round(v * unit); }

    private GradientDrawable bg(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radius));
        g.setColor(fill);
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(size));
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-condensed-medium" : "sans-serif-condensed",
            Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private void onTap(View v, final Runnable r) {
        v.setClickable(true);
        v.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                r.run();
            }
        });
    }

    private void send(String a) {
        bridge.action(a);
    }

    /** Text button. kind 0 = outline, 1 = primary (green), 2 = danger. */
    private TextView button(String label, int kind, Runnable r) {
        TextView b = text(label, 14, kind == 1 ? C_GREEN_INK : kind == 2 ? C_RED : C_TEXT, true);
        b.setLetterSpacing(0.08f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), 0, dp(14), 0);
        styleButton(b, kind, true);
        onTap(b, r);
        return b;
    }

    private void styleButton(TextView b, int kind, boolean enabled) {
        if (kind == 1) {
            b.setBackground(bg(enabled ? C_GREEN : 0xFF24412A, 0, 8));
            b.setTextColor(enabled ? C_GREEN_INK : 0xFF0D1E12);
        } else if (kind == 2) {
            b.setBackground(bg(C_CELL, enabled ? 0xFF7A2E24 : C_FRAME, 8));
            b.setTextColor(enabled ? C_RED : C_DIM);
        } else {
            b.setBackground(bg(C_CELL, C_FRAME, 8));
            b.setTextColor(enabled ? C_TEXT : C_DIM);
        }
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.6f);
    }

    private TextView squareButton(String label, Runnable r) {
        TextView b = text(label, 22, C_CYAN, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(bg(C_CELL, C_FRAME, 8));
        onTap(b, r);
        return b;
    }

    private LinearLayout panel(boolean vertical) {
        LinearLayout p = new LinearLayout(ctx);
        p.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        p.setBackground(bg(C_PANEL, C_FRAME, 12));
        p.setPadding(dp(10), dp(10), dp(10), dp(10));
        return p;
    }

    private TextView heading(String s) {
        TextView h = text(s.toUpperCase(Locale.ROOT), 12, C_MUTED, true);
        h.setLetterSpacing(0.12f);
        h.setPadding(dp(4), dp(10), dp(4), dp(6));
        return h;
    }

    private ScrollView scroller(View content) {
        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(true);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
    }

    /** Thin two-colour progress bar. */
    private final class Bar extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float value, second = -1f;
        private int color = C_CYAN;

        Bar(Context c) { super(c); }

        void set(float v, float v2, int col) {
            if (v == value && v2 == second && col == color) return;
            value = v; second = v2; color = col;
            invalidate();
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f;
            paint.setColor(0xFF0E2328);
            c.drawRoundRect(0, 0, w, h, r, r, paint);
            if (second >= 0f) {
                paint.setColor((color & 0x00FFFFFF) | 0x55000000);
                c.drawRoundRect(0, 0, w * clamp(second), h, r, r, paint);
            }
            paint.setColor(color);
            c.drawRoundRect(0, 0, Math.max(h, w * clamp(value)), h, r, r, paint);
        }

        private float clamp(float f) { return f < 0f ? 0f : f > 1f ? 1f : f; }
    }

    /* ------------------------------------------------------------------ */
    /*  Frame                                                              */
    /* ------------------------------------------------------------------ */

    private void ensureRoot() {
        if (root != null) return;
        root = new FrameLayout(ctx) {
            private final android.graphics.Paint edge = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.RectF hr = new android.graphics.RectF();

            @Override public void draw(android.graphics.Canvas c) {
                if (!holeRect(this, hr)) { super.draw(c); return; }
                /* everything (backdrop, panels) is cut out where the ship is drawn */
                c.save();
                if (android.os.Build.VERSION.SDK_INT >= 26) c.clipOutRect(hr);
                else clipOutOld(c, hr);
                super.draw(c);
                c.restore();
                edge.setStyle(android.graphics.Paint.Style.STROKE);
                edge.setStrokeWidth(Math.max(1f, unit));
                edge.setColor(C_FRAME);
                c.drawRoundRect(hr, dp(6), dp(6), edge);
            }
        };
        root.setWillNotDraw(false);
        root.setBackgroundColor(C_BACKDROP);
        root.setClickable(true);                 /* nothing reaches the game */
        root.setVisibility(View.GONE);
        parent.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));

        int side = dp(28);
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52), Gravity.TOP);
        hl.leftMargin = side; hl.rightMargin = side; hl.topMargin = dp(10);
        root.addView(header, hl);

        title = text("", 20, C_BRIGHT, true);
        title.setLetterSpacing(0.14f);
        header.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sources = new LinearLayout(ctx);
        sources.setOrientation(LinearLayout.HORIZONTAL);
        sources.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        sl.leftMargin = dp(24);
        header.addView(sources, sl);

        ruText = text("", 16, C_BRIGHT, true);
        ruText.setGravity(Gravity.CENTER);
        ruText.setPadding(dp(14), 0, dp(14), 0);
        ruText.setBackground(bg(C_PANEL, C_FRAME, 8));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        rl.rightMargin = dp(12);
        header.addView(ruText, rl);

        FrameLayout close = new FrameLayout(ctx);
        close.setBackground(bg(C_PANEL, C_FRAME, 8));
        ImageView x = new ImageView(ctx);
        x.setImageResource(R.drawable.ic_v2_cancel);
        x.setImageTintList(ColorStateList.valueOf(C_TEXT));
        close.addView(x, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        close.setContentDescription("Close");
        onTap(close, new Runnable() { @Override public void run() { send(prefix() + ".close"); } });
        header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(40)));

        body = new FrameLayout(ctx);
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        bl.leftMargin = side; bl.rightMargin = side; bl.topMargin = dp(72); bl.bottomMargin = dp(14);
        root.addView(body, bl);
    }

    @SuppressWarnings("deprecation")
    private static void clipOutOld(android.graphics.Canvas c, android.graphics.RectF r) {
        c.clipRect(r, android.graphics.Region.Op.DIFFERENCE);
    }

    /** The preview hole in root coordinates; false when there is none. */
    private boolean holeRect(View rootView, android.graphics.RectF out) {
        if (hole == null || hole.getParent() == null || !hole.isShown() || hole.getWidth() <= 0) return false;
        int[] a = new int[2], b = new int[2];
        hole.getLocationInWindow(a);
        rootView.getLocationInWindow(b);
        float x = a[0] - b[0], y = a[1] - b[1];
        out.set(x, y, x + hole.getWidth(), y + hole.getHeight());
        return true;
    }

    /** A transparent box the engine draws the rotating ship into. */
    private FrameLayout makeHole() {
        final FrameLayout h = new FrameLayout(ctx);
        h.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                sendHole();
            }
        });
        hole = h;
        return h;
    }

    /** Tell the engine where the hole is, in 1/10000 of the screen. */
    private void sendHole() {
        android.graphics.RectF r = new android.graphics.RectF();
        String key;
        if (root != null && root.getWidth() > 0 && holeRect(root, r)) {
            float w = root.getWidth(), h = root.getHeight();
            float inset = dp(2);
            key = String.format(Locale.US, "sv.rect %d %d %d %d",
                (int) ((r.left + inset) * 10000f / w), (int) ((r.top + inset) * 10000f / h),
                (int) ((r.right - inset) * 10000f / w), (int) ((r.bottom - inset) * 10000f / h));
        } else {
            key = "sv.rect 0 0 0 0";
        }
        if (root != null) root.invalidate();
        if (key.equals(holeKey)) return;
        holeKey = key;
        send(key);
    }

    private String prefix() {
        if ("build".equals(screen)) return "cm";
        if ("research".equals(screen)) return "rm";
        return "lm";
    }

    /** Called on the UI thread every poll tick. */
    void poll() {
        String s;
        try { s = bridge.state(); } catch (Throwable t) { return; }
        if (s == null || s.equals(last)) return;
        last = s;
        JSONObject o;
        try { o = new JSONObject(s); } catch (Exception e) { return; }
        String scr = o.optString("screen", "none");
        ensureRoot();
        if (!scr.equals(screen)) {
            screen = scr;
            body.removeAllViews();
            sources.removeAllViews();
            sourcesKey = "";
            listKey = "";
            buildRows.clear(); labRows.clear(); techRows.clear(); launchRows.clear();
            detailIndex = -1;
            infoTech = -1;
            launchView = -1;
            hole = null;
            holeKey = "";
            if ("build".equals(scr)) createBuild();
            else if ("research".equals(scr)) createResearch();
            else if ("launch".equals(scr)) createLaunch();
            if (hole == null) sendHole();
            root.setVisibility(isManager() ? View.VISIBLE : View.GONE);
            if (isManager()) root.bringToFront();
            if ("fe".equals(scr)) {
                fe.setVisibility(View.VISIBLE);
                fe.bringToFront();
            } else {
                fe.clear();
                fe.setVisibility(View.GONE);
            }
        }
        if ("fe".equals(scr)) {
            fe.update(o);
            return;
        }
        if ("build".equals(scr)) updateBuild(o);
        else if ("research".equals(scr)) updateResearch(o);
        else if ("launch".equals(scr)) updateLaunch(o);
    }

    private void setSources(JSONArray arr, int sel, final String verb) {
        StringBuilder key = new StringBuilder();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f != null) key.append(f.optInt("i")).append(':').append(f.optString("name")).append(';');
        }
        key.append('#').append(sel);
        if (key.toString().equals(sourcesKey)) return;
        sourcesKey = key.toString();
        sources.removeAllViews();
        if (arr == null || arr.length() < 2) return;       /* nothing to choose */
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            final int idx = f.optInt("i");
            TextView chip = text(f.optString("name"), 14, idx == sel ? C_BRIGHT : C_MUTED, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), 0, dp(14), 0);
            chip.setBackground(idx == sel ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_PANEL, C_FRAME, 8));
            onTap(chip, new Runnable() { @Override public void run() { send(verb + " " + idx); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            lp.rightMargin = dp(8);
            sources.addView(chip, lp);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Build manager                                                      */
    /* ------------------------------------------------------------------ */

    private final class BuildRow {
        final View view;
        final boolean header;
        int index;
        TextView name, cost, count;
        Bar bar;
        LinearLayout box;

        BuildRow(String headerText) {
            header = true;
            view = heading(headerText);
        }

        BuildRow() {
            header = false;
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(10), 0, dp(6), 0);

            LinearLayout mid = new LinearLayout(ctx);
            mid.setOrientation(LinearLayout.VERTICAL);
            mid.setGravity(Gravity.CENTER_VERTICAL);
            name = text("", 16, C_TEXT, true);
            mid.addView(name);
            bar = new Bar(ctx);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
            bl.topMargin = dp(6);
            mid.addView(bar, bl);
            box.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            cost = text("", 14, C_MUTED, false);
            cost.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            box.addView(cost, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.MATCH_PARENT));

            TextView minus = squareButton("−", new Runnable() { @Override public void run() {
                send("cm.dec " + index + " 1"); select(); } });
            minus.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                send("cm.dec " + index + " 5"); return true; } });
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(dp(46), dp(40));
            ml.leftMargin = dp(12);
            box.addView(minus, ml);

            count = text("0", 18, C_BRIGHT, true);
            count.setGravity(Gravity.CENTER);
            box.addView(count, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT));

            TextView plus = squareButton("+", new Runnable() { @Override public void run() {
                send("cm.inc " + index + " 1"); select(); } });
            plus.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                send("cm.inc " + index + " 5"); select(); return true; } });
            box.addView(plus, new LinearLayout.LayoutParams(dp(46), dp(40)));

            onTap(box, new Runnable() { @Override public void run() { select(); } });
            view = box;
        }

        void select() {
            detailIndex = index;
            send("cm.view " + index);
            for (BuildRow r : buildRows) r.styleSel();
        }

        void styleSel() {
            if (header) return;
            box.setBackground(index == detailIndex ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_CELL, C_FRAME, 8));
        }

        void update(JSONObject r) {
            index = r.optInt("i");
            int q = r.optInt("q"), b = r.optInt("b"), tot = r.optInt("tot");
            boolean paused = r.optInt("pause") != 0;
            name.setText(r.optString("name"));
            cost.setText(r.optInt("cost") + " RU");
            count.setText(String.valueOf(q + b));
            count.setTextColor(r.optInt("cap") != 0 ? C_RED : (q + b) > 0 ? C_BRIGHT : C_DIM);
            name.setTextColor(b > 0 ? (paused ? C_AMBER : C_CYAN) : q > 0 ? C_BRIGHT : C_TEXT);
            if (b > 0) {
                bar.setVisibility(View.VISIBLE);
                bar.set(r.optInt("p1") / 100f, tot > 1 ? r.optInt("p2") / 100f : -1f, paused ? C_AMBER : C_CYAN);
            } else {
                bar.setVisibility(View.GONE);
            }
            styleSel();
        }
    }

    private void createBuild() {
        title.setText("BUILD");
        LinearLayout cols = new LinearLayout(ctx);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(cols, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildList = new LinearLayout(ctx);
        buildList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout left = panel(true);
        left.setPadding(dp(8), dp(2), dp(8), dp(8));
        left.addView(scroller(buildList), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        cols.addView(left, weight(1.7f));

        LinearLayout right = panel(true);
        LinearLayout.LayoutParams rl = weight(1f);
        rl.leftMargin = dp(14);
        cols.addView(right, rl);

        detailName = text("Tap a ship", 18, C_BRIGHT, true);
        detailName.setPadding(dp(4), 0, dp(4), 0);
        right.addView(detailName);
        detailInfo = text("", 13, C_MUTED, false);
        detailInfo.setSingleLine(false);
        detailInfo.setMaxLines(2);
        detailInfo.setPadding(dp(4), dp(2), dp(4), dp(6));
        right.addView(detailInfo);
        /* the engine's rotating 3D model shows through this box */
        right.addView(makeHole(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        detailPause = button("PAUSE", 0, new Runnable() { @Override public void run() {
            if (detailIndex >= 0) send("cm.pause " + detailIndex); } });
        detailCancel = button("CANCEL", 2, new Runnable() { @Override public void run() {
            if (detailIndex >= 0) send("cm.cancel " + detailIndex); } });
        acts.addView(detailPause, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, dp(44), 1f);
        cl.leftMargin = dp(8);
        acts.addView(detailCancel, cl);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al.topMargin = dp(8);
        right.addView(acts, al);

        buildTotal = text("", 14, C_MUTED, false);
        buildTotal.setPadding(dp(4), dp(6), dp(4), dp(6));
        right.addView(buildTotal);
        buildGo = button("BUILD", 1, new Runnable() { @Override public void run() { send("cm.build"); } });
        buildGo.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(18));
        right.addView(buildGo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
    }

    private void updateBuild(JSONObject o) {
        ruText.setVisibility(View.VISIBLE);
        ruText.setText(String.format(Locale.US, "RU  %d", o.optInt("ru")));
        setSources(o.optJSONArray("factories"), o.optInt("sel"), "cm.factory");
        JSONArray rows = o.optJSONArray("rows");
        if (rows == null) rows = new JSONArray();

        StringBuilder key = new StringBuilder();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            key.append(r.optString("k")).append(r.optInt("i", -1)).append(r.optString("name")).append('|');
        }
        if (!key.toString().equals(listKey)) {
            listKey = key.toString();
            buildList.removeAllViews();
            buildRows.clear();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject r = rows.optJSONObject(i);
                if (r == null) continue;
                BuildRow row = "h".equals(r.optString("k")) ? new BuildRow(r.optString("name")) : new BuildRow();
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    row.header ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(56));
                if (!row.header) lp.bottomMargin = dp(6);
                buildList.addView(row.view, lp);
                buildRows.add(row);
            }
        }
        JSONObject sel = null;
        int ri = 0;
        for (int i = 0; i < rows.length() && ri < buildRows.size(); i++, ri++) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) { ri--; continue; }
            BuildRow row = buildRows.get(ri);
            if (!row.header) {
                row.update(r);
                if (row.index == detailIndex) sel = r;
            }
        }

        int queued = o.optInt("queued");
        buildTotal.setText(queued > 0 ? String.format(Locale.US, "Queued cost: %d RU", queued) : "Nothing queued");
        styleButton(buildGo, 1, queued > 0);

        if (sel != null) {
            int q = sel.optInt("q"), b = sel.optInt("b");
            detailName.setText(sel.optString("name"));
            StringBuilder info = new StringBuilder();
            info.append(sel.optInt("cost")).append(" RU each");
            if (b > 0) info.append("\nBuilding ").append(b).append(" · ").append(sel.optInt("p1")).append('%')
                           .append(sel.optInt("pause") != 0 ? " (paused)" : "");
            if (q > 0) info.append("\nQueued ").append(q).append(" — press BUILD to start");
            detailInfo.setText(info.toString());
            detailPause.setText(sel.optInt("pause") != 0 ? "RESUME" : "PAUSE");
            styleButton(detailPause, 0, b > 0);
            styleButton(detailCancel, 2, b > 0);
        } else {
            detailName.setText("Tap a ship");
            detailInfo.setText("+ adds one, hold + for five.\nThen press BUILD.");
            styleButton(detailPause, 0, false);
            styleButton(detailCancel, 2, false);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Research manager                                                   */
    /* ------------------------------------------------------------------ */

    private final class LabRow {
        final LinearLayout box;
        final TextView name, status;
        final Bar bar;
        final TextView stop;
        final int lab;
        boolean busy;

        LabRow(final int lab) {
            this.lab = lab;
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(10), 0, dp(6), 0);
            LinearLayout mid = new LinearLayout(ctx);
            mid.setOrientation(LinearLayout.VERTICAL);
            status = text("LAB " + (lab + 1), 11, C_MUTED, true);
            status.setLetterSpacing(0.1f);
            mid.addView(status);
            name = text("", 15, C_TEXT, true);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nl.topMargin = dp(3);
            mid.addView(name, nl);
            bar = new Bar(ctx);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
            bl.topMargin = dp(5);
            mid.addView(bar, bl);
            box.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            stop = squareButton("■", new Runnable() { @Override public void run() { send("rm.stop " + lab); } });
            stop.setTextColor(C_RED);
            stop.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(14));
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(dp(40), dp(38));
            sl.leftMargin = dp(8);
            box.addView(stop, sl);
            onTap(box, new Runnable() { @Override public void run() { send("rm.lab " + lab); } });
        }

        void update(JSONObject l) {
            int st = l.optInt("st");
            boolean sel = l.optInt("sel") != 0;
            box.setVisibility(st == 0 ? View.GONE : View.VISIBLE);   /* no research ship */
            busy = st == 2;
            if (st == 2) {
                name.setText(l.optString("name"));
                name.setTextColor(C_CYAN);
                status.setText(String.format(Locale.US, "LAB %d · %d%%", lab + 1, l.optInt("pct")));
                bar.setVisibility(View.VISIBLE);
                bar.set(l.optInt("pct") / 100f, -1f, C_CYAN);
                stop.setVisibility(View.VISIBLE);
            } else {
                name.setText(st == 3 ? "Starting…" : "Idle");
                name.setTextColor(C_DIM);
                status.setText("LAB " + (lab + 1));
                bar.setVisibility(View.GONE);
                stop.setVisibility(View.GONE);
            }
            box.setBackground(sel ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_CELL, C_FRAME, 8));
        }
    }

    private final class TechRow {
        final View view;
        final boolean header;
        TextView name, state;
        int id;

        TechRow(String h) { header = true; view = heading(h); }

        TechRow() {
            header = false;
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(10), 0, dp(10), 0);
            name = text("", 15, C_TEXT, true);
            box.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            state = text("", 12, C_MUTED, true);
            state.setLetterSpacing(0.08f);
            box.addView(state);
            onTap(box, new Runnable() { @Override public void run() {
                infoTech = id;
                send("rm.info " + id);
                for (TechRow t : techRows) t.styleSel();
            } });
            view = box;
        }

        void styleSel() {
            if (!header) view.setBackground(id == infoTech ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_CELL, C_FRAME, 8));
        }

        void update(JSONObject t) {
            id = t.optInt("id");
            int st = t.optInt("st");
            name.setText(t.optString("name"));
            if (st == 4) { state.setText("✓ DONE"); state.setTextColor(C_GREEN); name.setTextColor(C_MUTED); }
            else if (st == 2) { state.setText("RESEARCHING"); state.setTextColor(C_CYAN); name.setTextColor(C_CYAN); }
            else { state.setText(""); name.setTextColor(C_BRIGHT); }
            styleSel();
        }
    }

    private void createResearch() {
        title.setText("RESEARCH");
        LinearLayout cols = new LinearLayout(ctx);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(cols, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        labList = new LinearLayout(ctx);
        labList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout labs = panel(true);
        labs.setPadding(dp(8), dp(2), dp(8), dp(8));
        labs.addView(heading("Labs"));
        labs.addView(scroller(labList), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        cols.addView(labs, weight(1f));
        for (int i = 0; i < 6; i++) {
            LabRow r = new LabRow(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
            lp.bottomMargin = dp(6);
            labList.addView(r.box, lp);
            labRows.add(r);
        }

        techList = new LinearLayout(ctx);
        techList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout techs = panel(true);
        techs.setPadding(dp(8), dp(2), dp(8), dp(8));
        techs.addView(scroller(techList), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams tl = weight(1.3f);
        tl.leftMargin = dp(12);
        cols.addView(techs, tl);

        LinearLayout info = panel(true);
        LinearLayout.LayoutParams il = weight(1.3f);
        il.leftMargin = dp(12);
        cols.addView(info, il);
        info.addView(heading("Technology"));
        infoName = text("Tap a technology", 18, C_BRIGHT, true);
        infoName.setPadding(dp(4), 0, dp(4), 0);
        info.addView(infoName);
        infoText = text("", 14, C_TEXT, false);
        infoText.setSingleLine(false);
        infoText.setLineSpacing(0, 1.15f);
        infoText.setPadding(dp(4), dp(8), dp(4), dp(8));
        info.addView(scroller(infoText), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        researchGo = button("RESEARCH", 1, new Runnable() { @Override public void run() {
            if (infoTech >= 0) send("rm.research " + infoTech); } });
        researchGo.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(18));
        info.addView(researchGo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
    }

    private void updateResearch(JSONObject o) {
        ruText.setVisibility(View.GONE);
        JSONArray labs = o.optJSONArray("labs");
        int idle = 0;
        for (int i = 0; labs != null && i < labs.length() && i < labRows.size(); i++) {
            JSONObject l = labs.optJSONObject(i);
            if (l == null) continue;
            labRows.get(i).update(l);
            if (l.optInt("st") == 1) idle++;
        }

        JSONArray techs = o.optJSONArray("techs");
        if (techs == null) techs = new JSONArray();
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < techs.length(); i++) {
            JSONObject t = techs.optJSONObject(i);
            if (t != null) key.append(t.optString("k")).append(t.optInt("id", -1)).append(t.optString("name")).append('|');
        }
        if (!key.toString().equals(listKey)) {
            listKey = key.toString();
            techList.removeAllViews();
            techRows.clear();
            for (int i = 0; i < techs.length(); i++) {
                JSONObject t = techs.optJSONObject(i);
                if (t == null) continue;
                TechRow row = "h".equals(t.optString("k")) ? new TechRow(t.optString("name")) : new TechRow();
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    row.header ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(46));
                if (!row.header) lp.bottomMargin = dp(5);
                techList.addView(row.view, lp);
                techRows.add(row);
            }
        }
        int selState = -1;
        int ti = 0;
        for (int i = 0; i < techs.length() && ti < techRows.size(); i++) {
            JSONObject t = techs.optJSONObject(i);
            if (t == null) continue;
            TechRow row = techRows.get(ti++);
            if (!row.header) {
                row.update(t);
                if (row.id == infoTech) {
                    selState = t.optInt("st");
                    infoName.setText(t.optString("name"));
                }
            }
        }
        if (infoTech >= 0 && o.optInt("info", -1) == infoTech) {
            infoText.setText(o.optString("desc"));
        }
        if (infoTech < 0) {
            infoName.setText("Tap a technology");
            infoText.setText("Tap a lab first to choose where the research runs; otherwise the first free lab is used.");
        }
        boolean can = infoTech >= 0 && selState == 0 && idle > 0;
        researchGo.setText(selState == 4 ? "RESEARCHED" : selState == 2 ? "IN PROGRESS"
                           : (infoTech >= 0 && idle == 0) ? "NO FREE LAB" : "RESEARCH");
        styleButton(researchGo, 1, can);
    }

    /* ------------------------------------------------------------------ */
    /*  Launch manager                                                     */
    /* ------------------------------------------------------------------ */

    private TextView launchName;

    private final class LaunchRow {
        final LinearLayout box;
        final TextView name, count;
        int type;

        LaunchRow() {
            box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(12), 0, dp(6), 0);
            box.setBackground(bg(C_CELL, C_FRAME, 8));
            name = text("", 16, C_BRIGHT, true);
            box.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            count = text("", 18, C_CYAN, true);
            count.setGravity(Gravity.CENTER);
            box.addView(count, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.MATCH_PARENT));
            TextView go = button("LAUNCH", 0, new Runnable() { @Override public void run() { send("lm.launch " + type); } });
            box.addView(go, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
            onTap(box, new Runnable() { @Override public void run() { send("lm.view " + type); } });
        }

        void update(JSONObject s) {
            type = s.optInt("t");
            name.setText(s.optString("name"));
            count.setText("×" + s.optInt("n"));
            box.setBackground(type == launchView ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_CELL, C_FRAME, 8));
            if (type == launchView) launchName.setText(s.optString("name"));
        }
    }

    private void createLaunch() {
        title.setText("LAUNCH");
        LinearLayout cols = new LinearLayout(ctx);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(cols, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        launchList = new LinearLayout(ctx);
        launchList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout left = panel(true);
        left.setPadding(dp(8), dp(2), dp(8), dp(8));
        left.addView(heading("Docked ships"));
        left.addView(scroller(launchList), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        cols.addView(left, weight(1.7f));

        LinearLayout right = panel(true);
        LinearLayout.LayoutParams rl = weight(1f);
        rl.leftMargin = dp(14);
        cols.addView(right, rl);

        launchName = text("", 16, C_BRIGHT, true);
        launchName.setPadding(dp(4), 0, dp(4), dp(6));
        right.addView(launchName);
        right.addView(makeHole(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        fighterBar = new Bar(ctx);
        corvetteBar = new Bar(ctx);
        addCapacity(right, "Fighters", fighterBar);
        addCapacity(right, "Corvettes", corvetteBar);

        autoToggle = text("", 15, C_TEXT, true);
        autoToggle.setGravity(Gravity.CENTER_VERTICAL);
        autoToggle.setPadding(dp(12), 0, dp(12), 0);
        onTap(autoToggle, new Runnable() { @Override public void run() { send("lm.auto " + (autoOn ? 0 : 1)); } });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        al.topMargin = dp(8);
        al.bottomMargin = dp(8);
        right.addView(autoToggle, al);
        TextView all = button("LAUNCH ALL", 1, new Runnable() { @Override public void run() { send("lm.all"); } });
        all.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(18));
        right.addView(all, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
    }

    private void addCapacity(LinearLayout into, String label, Bar bar) {
        TextView t = text(label, 14, C_TEXT, false);
        t.setTag(label);
        t.setPadding(dp(4), dp(8), dp(4), dp(6));
        into.addView(t);
        into.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        bar.setTag(t);
    }

    private void setCapacity(Bar bar, String label, int used, int max) {
        TextView t = (TextView) bar.getTag();
        t.setText(max > 0 ? String.format(Locale.US, "%s  %d / %d", label, used, max) : label + "  —");
        bar.set(max > 0 ? used / (float) max : 0f, -1f, used >= max && max > 0 ? C_AMBER : C_CYAN);
    }

    private void updateLaunch(JSONObject o) {
        ruText.setVisibility(View.GONE);
        setSources(o.optJSONArray("carriers"), o.optInt("sel"), "lm.carrier");
        setCapacity(fighterBar, "Fighters", o.optInt("fUsed"), o.optInt("fMax"));
        setCapacity(corvetteBar, "Corvettes", o.optInt("cUsed"), o.optInt("cMax"));
        autoOn = o.optInt("auto") != 0;
        launchView = o.optInt("sv", -1);
        if (launchName != null) launchName.setText("");
        autoToggle.setText((autoOn ? "☑  " : "☐  ") + "Launch new ships automatically");
        autoToggle.setBackground(autoOn ? bg(C_SEL_FILL, C_CYAN, 8) : bg(C_CELL, C_FRAME, 8));

        JSONArray ships = o.optJSONArray("ships");
        if (ships == null) ships = new JSONArray();
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < ships.length(); i++) {
            JSONObject s = ships.optJSONObject(i);
            if (s != null) key.append(s.optInt("t")).append('|');
        }
        if (!key.toString().equals(listKey)) {
            listKey = key.toString();
            launchList.removeAllViews();
            launchRows.clear();
            if (ships.length() == 0) {
                TextView empty = text("No ships docked here", 15, C_DIM, false);
                empty.setPadding(dp(6), dp(12), dp(6), dp(12));
                launchList.addView(empty);
            }
            for (int i = 0; i < ships.length(); i++) {
                LaunchRow r = new LaunchRow();
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
                lp.bottomMargin = dp(6);
                launchList.addView(r.box, lp);
                launchRows.add(r);
            }
        }
        for (int i = 0; i < ships.length() && i < launchRows.size(); i++) {
            JSONObject s = ships.optJSONObject(i);
            if (s != null) launchRows.get(i).update(s);
        }
    }
}
