package org.homeworld.gok;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native front-end menus.
 *
 * The engine still runs its own menu screens (all the game logic lives in
 * their callbacks), but nothing of their look is kept: every screen is laid
 * out again here for a phone, from what its controls are (buttons, check
 * boxes, radio groups, sliders, lists, text fields) and which label belongs
 * to which control. Taps become real clicks on the engine control, sliders,
 * lists and text fields are set directly (gok_ui.c / FEFlow.c feUiAction).
 *
 * Layout: header (title + section tabs), the screen's groups as cards in
 * columns, a bottom action bar. Pop-ups become centred dialogs. The few
 * views only the engine can draw (colour pickers, previews) are shown live
 * inside a card: the engine re-draws them scaled into that box.
 */
final class FeNative extends FrameLayout {

    interface Sender { void send(String action); }

    private static final int C_TEXT      = 0xFFCFE7EA;
    private static final int C_BRIGHT    = 0xFFF2F6F7;
    private static final int C_MUTED     = 0xFF8FA9AE;
    private static final int C_DIM       = 0xFF5D7378;
    private static final int C_CYAN      = 0xFF5FD3DE;
    private static final int C_FRAME     = 0xFF1E4A52;
    private static final int C_BG        = 0xFF030A0E;
    private static final int C_BAR       = 0xFF061218;
    private static final int C_CARD      = 0xFF08161C;
    private static final int C_CELL      = 0xFF0C1E25;
    private static final int C_SEL_FILL  = 0xFF123A41;
    private static final int C_GREEN     = 0xFF4CCB5A;
    private static final int C_GREEN_INK = 0xFF04120A;
    private static final int C_SCRIM     = 0xB3000000;

    /** One engine control, in the engine's logical pixels. */
    private static final class El {
        int id, screen;
        char k;
        final RectF r = new RectF();
        int st, fh, just, val, max, sel = -1;
        String name = "", text = "";
        List<String> items;
        boolean used;
        /* associations */
        String caption = "", minLabel = "", maxLabel = "";
        El minus, plus;               /* stepper arrows around a value */
        boolean checked() { return (st & 1) != 0; }
        boolean disabled() { return (st & 2) != 0; }
        float cx() { return r.centerX(); }
        float cy() { return r.centerY(); }
        float area() { return r.width() * r.height(); }
    }

    private static final class Card {
        final RectF r = new RectF();
        String heading = "";
        final List<El> items = new ArrayList<El>();
        boolean loose;
    }

    private interface Binder { void bind(El e); }

    private final float unit;
    private final Sender sender;
    private String structKey = "";
    private final Map<Integer, Binder> binders = new HashMap<Integer, Binder>();
    private final List<LiveView> lives = new ArrayList<LiveView>();
    private final Map<Integer, String> mirrorSent = new HashMap<Integer, String>();
    private float logicalW = 1, logicalH = 1;
    private boolean game;
    private final Typeface condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);

    FeNative(Context c, float unit, Sender sender) {
        super(c);
        this.unit = unit;
        this.sender = sender;
        setClickable(true);                       /* the engine menus never see a touch */
        setWillNotDraw(false);
        getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() { syncMirrors(); return true; }
        });
    }

    private int dp(float v) { return Math.round(v * unit); }

    private void send(String a) { sender.send(a); }

    /* ------------------------------------------------------------------ */
    /*  Snapshot                                                          */
    /* ------------------------------------------------------------------ */

    void clear() {
        if (getChildCount() == 0 && structKey.isEmpty()) return;
        removeAllViews();
        binders.clear();
        lives.clear();
        structKey = "";
        if (!mirrorSent.isEmpty()) {
            mirrorSent.clear();
            send("fe.mirrors 0");
        }
        hideKeyboard();
    }

    void update(JSONObject o) {
        logicalW = Math.max(1, o.optInt("w", 1));
        logicalH = Math.max(1, o.optInt("h", 1));
        game = o.optInt("game") != 0;
        JSONArray scr = o.optJSONArray("screens");
        JSONArray arr = o.optJSONArray("atoms");
        List<int[]> screens = new ArrayList<int[]>();      /* [index, popup] */
        StringBuilder key = new StringBuilder(game ? "G" : "F");
        for (int i = 0; scr != null && i < scr.length(); i++) {
            JSONArray e = scr.optJSONArray(i);
            if (e == null) continue;
            screens.add(new int[] { e.optInt(0), e.optInt(2) });
            key.append('|').append(e.optInt(0)).append(e.optString(1));
        }
        List<El> els = new ArrayList<El>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONArray e = arr.optJSONArray(i);
            if (e == null || e.length() < 9) continue;
            El a = new El();
            a.id = e.optInt(0);
            a.screen = a.id / 256;
            String k = e.optString(1);
            a.k = k.isEmpty() ? '?' : k.charAt(0);
            a.r.set((float) e.optDouble(2), (float) e.optDouble(3), (float) e.optDouble(4), (float) e.optDouble(5));
            a.st = e.optInt(6);
            a.name = e.optString(7);
            a.text = clean(e.optString(8));
            if (a.k == 's') { a.fh = e.optInt(9); a.just = e.optInt(10); }
            else if (a.k == 'H' || a.k == 'V') { a.val = e.optInt(9); a.max = Math.max(1, e.optInt(10)); }
            else if (a.k == 'l') {
                a.sel = e.optInt(9, -1);
                JSONArray it = e.optJSONArray(10);
                a.items = new ArrayList<String>();
                for (int n = 0; it != null && n < it.length(); n++) a.items.add(clean(it.optString(n)));
            }
            if (a.r.width() <= 0 || a.r.height() <= 0) continue;
            if (a.k == 's' && a.text.trim().isEmpty()) continue;
            els.add(a);
            key.append(';').append(a.id).append(a.k);
            if (a.k == 's') key.append(a.text.hashCode());
            if (a.k == 'u') key.append(a.text.isEmpty() ? '0' : '1');   /* view or value: decided by text */
        }
        if (screens.isEmpty()) { clear(); return; }

        String k = key.toString();
        if (!k.equals(structKey)) {
            structKey = k;
            rebuild(screens, els);
        }
        for (El e : els) {
            Binder b = binders.get(e.id);
            if (b != null) b.bind(e);
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace("&&", "\u0001").replace("&", "").replace('\u0001', '&').trim();
    }

    /* ------------------------------------------------------------------ */
    /*  Building                                                          */
    /* ------------------------------------------------------------------ */

    private void rebuild(List<int[]> screens, List<El> els) {
        doneRadios.clear();
        removeAllViews();
        binders.clear();
        lives.clear();
        if (!mirrorSent.isEmpty()) {
            mirrorSent.clear();
            send("fe.mirrors 0");
        }
        hideKeyboard();

        /* the top-most full screen is a page, anything above it a dialog;
           over a running game everything is a dialog */
        int base = -1;
        if (!game) {
            for (int i = screens.size() - 1; i >= 0; i--) {
                if (screens.get(i)[1] == 0) { base = i; break; }
            }
            if (base < 0) base = 0;
        }
        setBackgroundColor(base >= 0 ? C_BG : 0x00000000);
        for (int i = Math.max(0, base); i < screens.size(); i++) {
            int index = screens.get(i)[0];
            List<El> mine = new ArrayList<El>();
            for (El e : els) if (e.screen == index) mine.add(e);
            if (i == base) {
                addView(buildPage(mine), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            } else {
                View scrim = new View(getContext());
                scrim.setBackgroundColor(C_SCRIM);
                scrim.setClickable(true);
                addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                addView(buildDialog(mine), new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            }
        }
    }

    /** Pairs labels with their controls; returns the leftover texts. */
    private void associate(List<El> els) {
        List<El> texts = new ArrayList<El>();
        for (El e : els) if (e.k == 's') texts.add(e);

        /* captions inside buttons */
        for (El b : els) {
            if (b.k != 'b' && b.k != 't') continue;
            List<El> in = new ArrayList<El>();
            for (El t : texts) if (!t.used && b.r.contains(t.cx(), t.cy())) in.add(t);
            sortReading(in);
            StringBuilder sb = new StringBuilder();
            for (El t : in) { if (sb.length() > 0) sb.append(' '); sb.append(t.text); t.used = true; }
            b.caption = sb.toString();
            if (b.caption.isEmpty() && (b.st & 4) != 0) { b.used = true; continue; }   /* picture-only: legacy art */
            if (b.caption.isEmpty()) b.caption = prettyName(b.name);
        }
        /* check boxes and radio buttons: the text inside or right after */
        for (El c : els) {
            if (c.k != 'c' && c.k != 'r') continue;
            El best = null;
            for (El t : texts) {
                if (t.used) continue;
                boolean inside = c.r.contains(t.cx(), t.cy());
                boolean after = vOverlap(c.r, t.r) > 0.5f * Math.min(c.r.height(), t.r.height())
                    && t.r.left >= c.r.left - 2 && t.r.left <= c.r.right + 24;
                if (inside || after) { if (best == null || t.r.left < best.r.left) best = t; }
            }
            if (best != null) { best.used = true; c.caption = absorbLines(best, texts); }
        }
        /* steppers: value region with small arrow regions either side */
        for (El v : els) {
            if (v.k != 'u') continue;
            for (El o : els) {
                if (o == v || o.k != 'u' || o.used || !o.text.isEmpty() || o.r.width() > 28 || o.r.height() > 28) continue;
                if (vOverlap(v.r, o.r) < 0.4f * Math.min(v.r.height(), o.r.height())) continue;
                if (o.r.right <= v.r.left + 4 && v.r.left - o.r.right < 30) { v.minus = o; }
                else if (o.r.left >= v.r.right - 4 && o.r.left - v.r.right < 30) { v.plus = o; }
            }
            if (v.minus != null && v.plus != null) { v.minus.used = true; v.plus.used = true; }
            else { v.minus = null; v.plus = null; }
        }
        /* sliders: caption above, end labels below */
        for (El s : els) {
            if (s.k != 'H' && s.k != 'V') continue;
            El cap = null;
            for (El t : texts) {
                if (t.used || hOverlap(s.r, t.r) <= 0) continue;
                if (t.r.bottom >= s.r.top - 22 && t.r.bottom <= s.r.top + 6 && t.r.top < s.r.top) {
                    if (cap == null || t.r.bottom > cap.r.bottom) cap = t;
                }
            }
            if (cap != null) { cap.used = true; s.caption = cap.text; }
            List<El> under = new ArrayList<El>();
            for (El t : texts) {
                if (t.used || hOverlap(s.r, t.r) <= 0) continue;
                if (t.r.top >= s.r.bottom - 6 && t.r.top <= s.r.bottom + 18) under.add(t);
            }
            Collections.sort(under, new Comparator<El>() {
                @Override public int compare(El a, El b) { return Float.compare(a.r.left, b.r.left); }
            });
            if (under.size() >= 2) {
                s.minLabel = under.get(0).text; under.get(0).used = true;
                El last = under.get(under.size() - 1);
                s.maxLabel = last.text; last.used = true;
            } else if (under.size() == 1) {
                El t = under.get(0);
                t.used = true;
                if (t.just == 2 || t.cx() > s.cx()) s.maxLabel = t.text; else s.minLabel = t.text;
            }
        }
        /* lists, fields, values: the text above or just left */
        for (El c : els) {
            if (c.k != 'l' && c.k != 'e' && c.k != 'u' && c.k != 'c') continue;
            if (c.k == 'c' && !c.caption.isEmpty()) continue;
            if (c.used) continue;
            RectF span = new RectF(c.r);
            if (c.minus != null) span.union(c.minus.r);
            if (c.plus != null) span.union(c.plus.r);
            El best = null;
            for (El t : texts) {
                if (t.used) continue;
                boolean above = t.r.bottom >= span.top - 24 && t.r.bottom <= span.top + 4 && t.r.top < span.top
                    && hOverlap(span, t.r) > 0.3f * Math.min(t.r.width(), span.width());
                boolean left = vOverlap(span, t.r) > 0.4f * Math.min(span.height(), t.r.height())
                    && t.r.right <= span.left + 6 && t.r.right >= span.left - 90;
                if (above || left) { if (best == null || dist(t, span) < dist(best, span)) best = t; }
            }
            if (best != null) { best.used = true; c.caption = absorbLines(best, texts); }
        }
        /* what is left: lines of one paragraph become one text */
        List<El> rest = new ArrayList<El>();
        for (El t : texts) if (!t.used) rest.add(t);
        sortReading(rest);
        for (El t : rest) {
            if (t.used) continue;
            t.used = true;
            t.text = absorbLines(t, texts);
            t.used = false;
        }
    }

    /** first's text plus the lines printed right under it in the same column. */
    private static String absorbLines(El first, List<El> texts) {
        StringBuilder sb = new StringBuilder(first.text);
        El cur = first;
        for (;;) {
            El next = null;
            for (El t : texts) {
                if (t.used || t == first || t.k != 's') continue;
                boolean column = Math.abs(t.r.left - cur.r.left) <= 6
                    || (cur.just == 3 && Math.abs(t.cx() - cur.cx()) <= 8);
                float step = t.r.top - cur.r.top;
                float pitch = Math.max(cur.r.height(), 8f);
                if (!column || step <= 2 || step > pitch * 1.4f) continue;
                if (first.fh > 0 && t.fh > 0 && t.fh != first.fh) continue;
                if (next == null || t.r.top < next.r.top) next = t;
            }
            if (next == null) break;
            next.used = true;
            sb.append(' ').append(next.text);
            cur = next;
        }
        return sb.toString();
    }

    private static float dist(El t, RectF r) {
        return Math.abs(t.r.bottom - r.top) + Math.abs(t.r.left - r.left) * 0.25f;
    }

    private static float vOverlap(RectF a, RectF b) {
        return Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
    }

    private static float hOverlap(RectF a, RectF b) {
        return Math.min(a.right, b.right) - Math.max(a.left, b.left);
    }

    private static void sortReading(List<El> l) {
        Collections.sort(l, new Comparator<El>() {
            @Override public int compare(El a, El b) {
                if (Math.abs(a.r.top - b.r.top) > 4) return Float.compare(a.r.top, b.r.top);
                return Float.compare(a.r.left, b.r.left);
            }
        });
    }

    /** "Skirmish_Basic-TO-Skirmish_Colour" -> "Skirmish Colour". */
    private static String prettyName(String n) {
        if (n == null || n.isEmpty()) return "";
        int to = n.indexOf("-TO-");
        if (to >= 0) n = n.substring(to + 4);
        n = n.replaceAll("^(FE|MG|OP|CS|TA|SP|LM|CM|RM|LG|SV)_", "");
        n = n.replace('_', ' ').replaceAll("([a-z])([A-Z])", "$1 $2").trim();
        return n.toUpperCase(Locale.ROOT);
    }

    private El takeTitle(List<El> els, RectF bounds, float band) {
        El best = null;
        for (El t : els) {
            if (t.k != 's' || t.used) continue;
            if (t.r.top > bounds.top + bounds.height() * band) continue;
            if (!bounds.contains(t.cx(), t.cy()) && bounds.width() < logicalW * 0.9f) continue;
            if (best == null || t.fh > best.fh || (t.fh == best.fh && t.r.top < best.r.top)) best = t;
        }
        if (best != null) best.used = true;
        return best;
    }

    /** Groups controls into the screen's frames (cards). */
    private List<Card> cards(List<El> els, RectF bounds, List<El> loose) {
        float screenArea = bounds.width() * bounds.height();
        List<El> buttons = new ArrayList<El>();
        for (El e : els) if (e.k == 'b' || e.k == 't') buttons.add(e);
        List<Card> cards = new ArrayList<Card>();
        for (El f : els) {
            if (f.k != 'p') continue;
            if (f.area() > 0.55f * screenArea || f.area() < 200) continue;
            boolean hugsButton = false;
            for (El b : buttons) {
                if (f.r.contains(b.cx(), b.cy()) && f.area() < 2.2f * b.area()) { hugsButton = true; break; }
            }
            if (hugsButton) continue;
            Card c = new Card();
            c.r.set(f.r);
            cards.add(c);
        }
        /* a frame inside another frame is part of that card */
        List<Card> outer = new ArrayList<Card>();
        for (Card c : cards) {
            boolean inner = false;
            for (Card o : cards) {
                if (o != c && o.r.contains(c.r) && !(c.r.contains(o.r) && cards.indexOf(o) > cards.indexOf(c))) { inner = true; break; }
            }
            if (!inner) outer.add(c);
        }
        cards = outer;
        /* headings sit on or just above their frame */
        for (Card c : cards) {
            El best = null;
            for (El t : els) {
                if (t.k != 's' || t.used) continue;
                if (t.r.bottom < c.r.top - 20 || t.r.top > c.r.top + 10) continue;
                if (t.cx() < c.r.left - 10 || t.cx() > c.r.right + 10) continue;
                if (best == null || t.r.top < best.r.top) best = t;
            }
            if (best != null) { best.used = true; c.heading = absorbLines(best, els); }
        }
        for (El e : els) {
            if (e.used || e.k == 'p') continue;
            Card home = null;
            for (Card c : cards) {
                if (c.r.contains(e.cx(), e.cy()) && (home == null || c.r.width() * c.r.height() < home.r.width() * home.r.height())) home = c;
            }
            if (home != null) home.items.add(e);
            else loose.add(e);
        }
        List<Card> out = new ArrayList<Card>();
        for (Card c : cards) {
            if (c.items.isEmpty()) continue;
            if (c.items.size() == 1 && c.heading.isEmpty()) { loose.add(c.items.get(0)); continue; }  /* a frame round one control */
            out.add(c);
        }
        return out;
    }

    private View buildPage(List<El> els) {
        RectF bounds = new RectF(0, 0, logicalW, logicalH);
        associate(els);
        El title = takeTitle(els, bounds, 0.2f);
        List<El> loose = new ArrayList<El>();
        List<Card> cards = cards(els, bounds, loose);

        /* buttons outside every card: bottom bar or section tabs / menu */
        List<El> footer = new ArrayList<El>(), tabs = new ArrayList<El>(), rest = new ArrayList<El>();
        List<El> free = new ArrayList<El>();
        for (El e : loose) {
            if (e.k == 'b' || e.k == 't') {
                if (e.cy() > logicalH * 0.80f) footer.add(e); else free.add(e);
            } else rest.add(e);
        }
        boolean menu = cards.isEmpty() && !hasControls(rest);
        if (menu) tabs.addAll(free);
        else {
            /* section tabs: the buttons lined up with the current section's
               (unnamed) button; any other free button is an action of the page */
            List<El> current = new ArrayList<El>();
            for (El b : free) if (b.k == 'b' && b.name.isEmpty()) current.add(b);
            for (El b : free) {
                boolean tab = false;
                for (El c : current) {
                    boolean sameSize = Math.abs(b.r.width() - c.r.width()) <= 4 && Math.abs(b.r.height() - c.r.height()) <= 4;
                    boolean lined = Math.abs(b.r.left - c.r.left) <= 4 || Math.abs(b.r.top - c.r.top) <= 4;
                    if (b == c || (sameSize && lined && b.k == 'b')) { tab = true; break; }
                }
                if (tab) tabs.add(b); else rest.add(b);
            }
        }

        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(LinearLayout.VERTICAL);

        /* header */
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(8), dp(12), dp(8));
        header.setBackgroundColor(C_BAR);
        TextView t = label(title != null ? title.text : (menu ? "HOMEWORLD" : ""), 22, C_BRIGHT, true);
        t.setLetterSpacing(0.06f);
        header.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (!menu && !tabs.isEmpty()) {
            sortReading(tabs);
            HorizontalScrollView hs = new HorizontalScrollView(getContext());
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (El b : tabs) {
                TextView chip = chip(b);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
                lp.leftMargin = dp(8);
                row.addView(chip, lp);
            }
            hs.addView(row);
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            hl.leftMargin = dp(16);
            header.addView(hs, hl);
        }
        page.addView(header, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)));
        View line = new View(getContext());
        line.setBackgroundColor(C_FRAME);
        page.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        ScrollView scroll = new ScrollView(getContext());
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.getViewTreeObserver().addOnScrollChangedListener(new ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { invalidate(); }
        });
        if (menu) {
            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(24), dp(16), dp(24), dp(16));
            sortReading(tabs);
            for (El b : tabs) {
                TextView btn = button(b, false);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(18));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(340), dp(54));
                lp.topMargin = dp(6);
                lp.bottomMargin = dp(6);
                col.addView(btn, lp);
            }
            for (El e : rest) {
                if (e.k == 'u' && !e.text.isEmpty()) {          /* version number and the like */
                    final TextView info = label(e.text.replace('\t', ' '), 12, C_DIM, false);
                    info.setGravity(Gravity.CENTER);
                    info.setPadding(0, dp(16), 0, 0);
                    col.addView(info, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    binders.put(e.id, new Binder() {
                        @Override public void bind(El x) { setText(info, x.text.replace('\t', ' ')); }
                    });
                } else addItem(col, e, rest);
            }
            FrameLayout center = new FrameLayout(getContext());
            center.addView(col, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            scroll.addView(center, new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            if (!rest.isEmpty()) {
                Card c = new Card();
                c.loose = true;
                c.r.set(rest.get(0).r);
                for (El e : rest) { c.items.add(e); c.r.union(e.r); }
                cards.add(c);
            }
            scroll.addView(columns(cards, widthDp() - 24), new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        if (!footer.isEmpty()) page.addView(actionBar(footer, true), new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(68)));
        return page;
    }

    private View buildDialog(List<El> els) {
        /* the pop-up's outer frame gives its bounds */
        El frame = null;
        for (El e : els) if (e.k == 'p' && (frame == null || e.area() > frame.area())) frame = e;
        RectF bounds = new RectF();
        if (frame != null) bounds.set(frame.r);
        else {
            boolean firstOne = true;
            for (El e : els) { if (firstOne) { bounds.set(e.r); firstOne = false; } else bounds.union(e.r); }
        }
        if (frame != null) frame.used = true;
        associate(els);
        El title = takeTitle(els, bounds, 0.3f);
        List<El> loose = new ArrayList<El>();
        List<El> rest = new ArrayList<El>();
        for (El e : els) if (e != frame) rest.add(e);
        List<Card> cards = cards(rest, bounds, loose);
        List<El> buttons = new ArrayList<El>(), other = new ArrayList<El>();
        for (El e : loose) { if (e.k == 'b' || e.k == 't') buttons.add(e); else other.add(e); }

        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(bg(C_CARD, C_FRAME, 14));
        box.setPadding(dp(20), dp(16), dp(20), dp(14));
        box.setClickable(true);
        if (title != null) {
            TextView tv = label(title.text, 20, C_BRIGHT, true);
            tv.setPadding(0, 0, 0, dp(8));
            box.addView(tv);
        }
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        sortReading(other);
        for (El e : other) addItem(body, e, other);
        if (!cards.isEmpty()) {
            body.addView(columns(cards, Math.min(widthDp() * 0.9f, 760) - 40));
        }
        ScrollView sv = new ScrollView(getContext());
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(body);
        sv.getViewTreeObserver().addOnScrollChangedListener(new ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { invalidate(); }
        });
        box.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        sortReading(buttons);
        if (!buttons.isEmpty()) {
            boolean oneRow = buttons.size() <= 3;
            if (oneRow) {
                for (El b : buttons) if (Math.abs(b.cy() - buttons.get(0).cy()) > 8) { oneRow = false; break; }
            }
            if (oneRow) {
                LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56));
                al.topMargin = dp(10);
                box.addView(actionBar(buttons, false), al);
            } else {
                for (El b : buttons) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
                    lp.topMargin = dp(8);
                    box.addView(button(b, false), lp);
                }
            }
        }
        int w = dp(Math.min(widthDp() * 0.9f, cards.size() > 1 ? 760 : 480));
        box.setMinimumWidth(w);
        FrameLayout holder = new FrameLayout(getContext()) {
            @Override protected void onMeasure(int ws, int hs) {
                int maxH = (int) (MeasureSpec.getSize(hs) * 0.92f);
                super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(ws), w), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            }
        };
        holder.addView(box, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return holder;
    }

    private float widthDp() {
        float w = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        return w / unit;
    }

    private static boolean hasControls(List<El> l) {
        for (El e : l) if (e.k != 's' && e.k != 'v' && e.k != 'u') return true;
        return false;
    }

    /** Cards in columns, keeping the designer's left-to-right order. */
    private View columns(List<Card> cards, float widthDp) {
        int n = Math.max(1, Math.min(cards.size(), (int) (widthDp / 300f)));
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        for (Card c : cards) { minX = Math.min(minX, c.r.centerX()); maxX = Math.max(maxX, c.r.centerX()); }
        List<List<Card>> cols = new ArrayList<List<Card>>();
        for (int i = 0; i < n; i++) cols.add(new ArrayList<Card>());
        for (Card c : cards) {
            int i = maxX - minX < 1 ? 0 : (int) ((c.r.centerX() - minX) / (maxX - minX + 0.001f) * n);
            cols.get(Math.max(0, Math.min(n - 1, i))).add(c);
        }
        /* don't leave a column empty while another holds several cards */
        for (int i = 0; i < n; i++) {
            if (!cols.get(i).isEmpty()) continue;
            int big = 0;
            for (int j = 0; j < n; j++) if (cols.get(j).size() > cols.get(big).size()) big = j;
            if (cols.get(big).size() > 1) cols.get(i).add(cols.get(big).remove(cols.get(big).size() - 1));
        }
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        for (List<Card> col : cols) {
            if (col.isEmpty()) continue;
            Collections.sort(col, new Comparator<Card>() {
                @Override public int compare(Card a, Card b) { return Float.compare(a.r.top, b.r.top); }
            });
            LinearLayout v = new LinearLayout(getContext());
            v.setOrientation(LinearLayout.VERTICAL);
            for (Card c : col) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(12);
                v.addView(card(c), lp);
            }
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cl.leftMargin = dp(6);
            cl.rightMargin = dp(6);
            row.addView(v, cl);
        }
        return row;
    }

    private View card(Card c) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(bg(C_CARD, C_FRAME, 12));
        box.setPadding(dp(14), dp(10), dp(14), dp(12));
        if (!c.heading.isEmpty()) {
            TextView h = label(c.heading.toUpperCase(Locale.ROOT), 13, C_CYAN, true);
            h.setLetterSpacing(0.1f);
            h.setPadding(0, 0, 0, dp(6));
            box.addView(h);
        }
        List<El> items = new ArrayList<El>(c.items);
        sortReading(items);
        for (El e : items) addItem(box, e, items);
        return box;
    }

    /* ------------------------------------------------------------------ */
    /*  Controls                                                          */
    /* ------------------------------------------------------------------ */

    private final List<El> doneRadios = new ArrayList<El>();

    private void addItem(LinearLayout into, El e, List<El> siblings) {
        switch (e.k) {
            case 'b':
            case 't': {
                TextView b = button(e, false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
                lp.topMargin = dp(6);
                into.addView(b, lp);
                break;
            }
            case 'c':
                into.addView(checkRow(e), rowLp(48));
                break;
            case 'r': {
                if (doneRadios.contains(e)) break;
                for (El o : siblings) {
                    if (o.k == 'r' && o.name.equals(e.name) && !doneRadios.contains(o)) {
                        doneRadios.add(o);
                        into.addView(radioRow(o), rowLp(44));
                    }
                }
                break;
            }
            case 'H':
            case 'V':
                into.addView(slider(e), rowLp(LinearLayout.LayoutParams.WRAP_CONTENT));
                break;
            case 'l':
                into.addView(list(e), rowLp(LinearLayout.LayoutParams.WRAP_CONTENT));
                break;
            case 'e':
                into.addView(field(e), rowLp(LinearLayout.LayoutParams.WRAP_CONTENT));
                break;
            case 'u':
                if (e.minus != null) into.addView(stepper(e), rowLp(52));
                else if (!e.text.isEmpty()) into.addView(valueRow(e), rowLp(LinearLayout.LayoutParams.WRAP_CONTENT));
                else into.addView(live(e), rowLp(LinearLayout.LayoutParams.WRAP_CONTENT));
                break;
            case 'v': {
                View l = new View(getContext());
                l.setBackgroundColor(C_FRAME);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                lp.topMargin = dp(8);
                lp.bottomMargin = dp(8);
                into.addView(l, lp);
                break;
            }
            case 's': {
                boolean big = e.fh >= 16;
                TextView t = label(e.text, big ? 16 : 14, big ? C_BRIGHT : C_MUTED, big);
                t.setSingleLine(false);
                t.setPadding(0, dp(4), 0, dp(4));
                if (e.just == 3) t.setGravity(Gravity.CENTER_HORIZONTAL);
                into.addView(t);
                final TextView tv = t;
                binders.put(e.id, new Binder() { @Override public void bind(El x) { setText(tv, x.text); } });
                break;
            }
            default:
                break;
        }
    }

    private LinearLayout.LayoutParams rowLp(int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h < 0 ? h : dp(h));
        lp.topMargin = dp(4);
        return lp;
    }

    private TextView button(final El e, boolean primary) {
        final TextView b = label(e.caption, 15, primary ? C_GREEN_INK : C_BRIGHT, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(dp(16), 0, dp(16), 0);
        final boolean prim = primary;
        tap(b, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                boolean on = x.k == 't' && x.checked();
                if (prim) b.setBackground(bg(x.disabled() ? 0xFF24412A : C_GREEN, 0, 10));
                else b.setBackground(bg(on ? C_SEL_FILL : C_CELL, on ? C_CYAN : C_FRAME, 10));
                b.setAlpha(x.disabled() ? 0.45f : 1f);
                b.setEnabled(!x.disabled());
            }
        });
        binders.get(e.id).bind(e);
        return b;
    }

    /** Section tab in the header; the current section has no action. */
    private TextView chip(final El e) {
        final TextView c = label(e.caption, 14, C_TEXT, true);
        c.setGravity(Gravity.CENTER);
        c.setSingleLine(true);
        c.setPadding(dp(16), 0, dp(16), 0);
        final boolean current = e.name.isEmpty();
        if (!current) tap(c, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                boolean sel = current || (x.k == 't' && x.checked());
                c.setBackground(bg(sel ? C_SEL_FILL : C_CELL, sel ? C_CYAN : C_FRAME, 20));
                c.setTextColor(sel ? C_BRIGHT : C_TEXT);
                c.setAlpha(x.disabled() && !sel ? 0.45f : 1f);
            }
        });
        binders.get(e.id).bind(e);
        return c;
    }

    /** Bottom bar: first button left (back), the last one primary on the right. */
    private View actionBar(List<El> buttons, boolean page) {
        Collections.sort(buttons, new Comparator<El>() {
            @Override public int compare(El a, El b) { return Float.compare(a.r.left, b.r.left); }
        });
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        if (page) {
            bar.setBackgroundColor(C_BAR);
            bar.setPadding(dp(14), dp(8), dp(14), dp(8));
        }
        for (int i = 0; i < buttons.size(); i++) {
            El e = buttons.get(i);
            boolean primary = buttons.size() > 1 && i == buttons.size() - 1;
            TextView b = button(e, primary);
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(16));
            LinearLayout.LayoutParams lp = page
                ? new LinearLayout.LayoutParams(dp(200), LinearLayout.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.leftMargin = dp(10);
            if (page && i == buttons.size() - 1 && buttons.size() > 1) {
                View gap = new View(getContext());
                bar.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
            }
            bar.addView(b, lp);
        }
        return bar;
    }

    private View checkRow(final El e) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = label(e.caption.isEmpty() ? prettyName(e.name) : e.caption, 15, C_TEXT, false);
        t.setSingleLine(false);
        t.setMaxLines(2);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final Toggle sw = new Toggle(getContext(), false);
        row.addView(sw, new LinearLayout.LayoutParams(dp(48), dp(28)));
        tap(row, "fe.tap " + e.id);
        final View r = row;
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                sw.set(x.checked());
                r.setAlpha(x.disabled() ? 0.45f : 1f);
                r.setEnabled(!x.disabled());
            }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    private View radioRow(final El e) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), 0, dp(10), 0);
        final Toggle dot = new Toggle(getContext(), true);
        row.addView(dot, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = label(e.caption.isEmpty() ? prettyName(e.name) : e.caption, 15, C_TEXT, false);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = dp(12);
        row.addView(t, tl);
        tap(row, "fe.tap " + e.id);
        final View r = row;
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                dot.set(x.checked());
                r.setBackground(bg(x.checked() ? C_SEL_FILL : C_CELL, x.checked() ? C_CYAN : C_FRAME, 10));
                r.setAlpha(x.disabled() ? 0.45f : 1f);
                r.setEnabled(!x.disabled());
            }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    private View slider(final El e) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView cap = label(e.caption.isEmpty() ? prettyName(e.name) : e.caption, 15, C_TEXT, false);
        top.addView(cap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView value = label("", 15, C_CYAN, true);
        top.addView(value);
        box.addView(top);
        final SeekBar bar = new SeekBar(getContext());
        bar.setMax(e.max);
        if (Build.VERSION.SDK_INT >= 21) {
            bar.setProgressTintList(ColorStateList.valueOf(C_CYAN));
            bar.setThumbTintList(ColorStateList.valueOf(C_BRIGHT));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(C_FRAME));
        }
        final boolean[] tracking = { false };
        final long[] lastSent = { 0 };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                value.setText(percent(p, s.getMax()));
                if (!user) return;
                long now = SystemClock.uptimeMillis();
                if (now - lastSent[0] > 90) { lastSent[0] = now; send("fe.slide " + e.id + " " + p); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {
                tracking[0] = true;
                s.getParent().requestDisallowInterceptTouchEvent(true);
            }
            @Override public void onStopTrackingTouch(SeekBar s) {
                tracking[0] = false;
                send("fe.slide " + e.id + " " + s.getProgress());
            }
        });
        box.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));
        if (!e.minLabel.isEmpty() || !e.maxLabel.isEmpty()) {
            LinearLayout ends = new LinearLayout(getContext());
            ends.setOrientation(LinearLayout.HORIZONTAL);
            ends.addView(label(e.minLabel, 12, C_DIM, false), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            ends.addView(label(e.maxLabel, 12, C_DIM, false));
            box.addView(ends);
        }
        final View b = box;
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                if (bar.getMax() != x.max) bar.setMax(x.max);
                if (!tracking[0] && bar.getProgress() != x.val) bar.setProgress(x.val);
                value.setText(percent(bar.getProgress(), bar.getMax()));
                bar.setEnabled(!x.disabled());
                b.setAlpha(x.disabled() ? 0.45f : 1f);
            }
        });
        binders.get(e.id).bind(e);
        return box;
    }

    private static String percent(int v, int max) {
        return Math.round(100f * v / Math.max(1, max)) + "%";
    }

    private View list(final El e) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        if (!e.caption.isEmpty()) {
            TextView c = label(e.caption, 13, C_MUTED, true);
            c.setPadding(0, dp(4), 0, dp(4));
            box.addView(c);
        }
        final LinearLayout rows = new LinearLayout(getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        final ScrollView sv = new ScrollView(getContext());
        sv.setBackground(bg(C_CELL, C_FRAME, 10));
        sv.setPadding(dp(4), dp(4), dp(4), dp(4));
        sv.addView(rows);
        sv.setOnTouchListener(new OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            }
        });
        final float logicalRows = Math.max(3, e.r.height() / 14f);
        box.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            dp(Math.min(280, Math.max(140, logicalRows * 22)))));
        final List<String> shown = new ArrayList<String>();
        final int[] selShown = { -2 };
        final long[] lastTap = { 0 };
        final int[] lastIdx = { -1 };
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                List<String> items = x.items != null ? x.items : new ArrayList<String>();
                if (items.equals(shown) && x.sel == selShown[0]) return;
                boolean same = items.equals(shown);
                shown.clear();
                shown.addAll(items);
                selShown[0] = x.sel;
                if (!same) {
                    rows.removeAllViews();
                    if (items.isEmpty()) {
                        TextView none = label("—", 15, C_DIM, false);
                        none.setPadding(dp(12), dp(12), dp(12), dp(12));
                        rows.addView(none);
                    }
                    for (int i = 0; i < items.size(); i++) {
                        final int idx = i;
                        LinearLayout row = new LinearLayout(getContext());
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(dp(12), 0, dp(12), 0);
                        String[] cols = items.get(i).split("\t");
                        TextView first = label(cols.length > 0 ? cols[0] : "", 15, C_TEXT, false);
                        first.setSingleLine(true);
                        first.setEllipsize(TextUtils.TruncateAt.END);
                        row.addView(first, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        for (int c = 1; c < cols.length; c++) {
                            if (cols[c].trim().isEmpty()) continue;
                            TextView o = label(cols[c].trim(), 13, C_MUTED, false);
                            o.setSingleLine(true);
                            o.setPadding(dp(12), 0, 0, 0);
                            row.addView(o);
                        }
                        row.setClickable(true);
                        row.setOnClickListener(new OnClickListener() {
                            @Override public void onClick(View v) {
                                long now = SystemClock.uptimeMillis();
                                boolean dbl = lastIdx[0] == idx && now - lastTap[0] < 450;
                                lastTap[0] = now;
                                lastIdx[0] = idx;
                                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                                send("fe.list " + e.id + " " + idx + " " + (dbl ? 1 : 0));
                            }
                        });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
                        lp.bottomMargin = dp(2);
                        rows.addView(row, lp);
                    }
                }
                for (int i = 0; i < rows.getChildCount() && i < items.size(); i++) {
                    View row = rows.getChildAt(i);
                    row.setBackground(i == x.sel ? bg(C_SEL_FILL, C_CYAN, 8) : null);
                }
            }
        });
        binders.get(e.id).bind(e);
        return box;
    }

    private View field(final El e) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        if (!e.caption.isEmpty()) {
            TextView c = label(e.caption, 13, C_MUTED, true);
            c.setPadding(0, dp(4), 0, dp(4));
            box.addView(c);
        }
        final EditText ed = new EditText(getContext());
        ed.setSingleLine(true);
        ed.setTextColor(C_BRIGHT);
        ed.setHintTextColor(C_DIM);
        ed.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(16));
        ed.setBackground(bg(C_CELL, C_FRAME, 10));
        ed.setPadding(dp(12), 0, dp(12), 0);
        ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ed.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        final String[] sent = { e.text };
        ed.setText(e.text);
        final Runnable commit = new Runnable() {
            @Override public void run() {
                String v = ed.getText().toString();
                if (v.equals(sent[0])) return;
                sent[0] = v;
                send("fe.text " + e.id + " " + v);
            }
        };
        ed.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent ev) {
                commit.run();
                hideKeyboard();
                ed.clearFocus();
                return true;
            }
        });
        ed.setOnFocusChangeListener(new OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) { if (!has) commit.run(); }
        });
        box.addView(ed, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                if (!ed.hasFocus() && !x.text.equals(ed.getText().toString())) {
                    ed.setText(x.text);
                    sent[0] = x.text;
                }
                ed.setEnabled(!x.disabled());
            }
        });
        return box;
    }

    /** What an engine region prints: caption on the left, value on the right. */
    private View valueRow(final El e) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(40));
        row.setPadding(dp(12), dp(6), dp(12), dp(6));
        row.setBackground(bg(C_CELL, C_FRAME, 10));
        if (!e.caption.isEmpty()) {
            TextView c = label(e.caption, 14, C_MUTED, false);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cl.rightMargin = dp(12);
            row.addView(c, cl);
        }
        final TextView v = label("", 15, C_BRIGHT, true);
        v.setGravity(e.caption.isEmpty() ? Gravity.START : Gravity.END);
        v.setSingleLine(false);
        v.setMaxLines(3);
        row.addView(v, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tap(row, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                String s = x.text.replace('\t', ' ').replaceAll(" {2,}", "  ").trim();
                setText(v, s.isEmpty() ? "—" : s);
            }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    private View stepper(final El e) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView c = label(e.caption.isEmpty() ? prettyName(e.name) : e.caption, 15, C_TEXT, false);
        row.addView(c, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = label("−", 22, C_BRIGHT, true);
        minus.setGravity(Gravity.CENTER);
        minus.setBackground(bg(C_CELL, C_FRAME, 10));
        tap(minus, "fe.tap " + e.minus.id);
        row.addView(minus, new LinearLayout.LayoutParams(dp(48), dp(44)));
        final TextView v = label("", 18, C_CYAN, true);
        v.setGravity(Gravity.CENTER);
        row.addView(v, new LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView plus = label("+", 22, C_BRIGHT, true);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(bg(C_CELL, C_FRAME, 10));
        tap(plus, "fe.tap " + e.plus.id);
        row.addView(plus, new LinearLayout.LayoutParams(dp(48), dp(44)));
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) { setText(v, x.text.replace('\t', ' ').trim()); }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    /* ------------------------------------------------------------------ */
    /*  Live engine views                                                 */
    /* ------------------------------------------------------------------ */

    private View live(El e) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        if (!e.caption.isEmpty()) {
            TextView c = label(e.caption, 13, C_MUTED, true);
            c.setPadding(0, dp(4), 0, dp(4));
            box.addView(c);
        }
        LiveView lv = new LiveView(getContext(), e.id, e.r.width() / e.r.height());
        lives.add(lv);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(lv, lp);
        return box;
    }

    /** A see-through box the engine draws one of its views into; touches go to it. */
    private final class LiveView extends View {
        final int id;
        final float aspect;
        private long lastMove;

        LiveView(Context c, int id, float aspect) {
            super(c);
            this.id = id;
            this.aspect = Math.max(0.3f, Math.min(4f, aspect));
        }

        /* always exactly the engine view's shape: no letter-boxing */
        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int h = (int) (w / aspect);
            int maxH = dp(240), minH = dp(48);
            if (h > maxH) h = maxH;
            if (h < minH) h = minH;
            int ww = Math.min(w, (int) (h * aspect));
            setMeasuredDimension(ww, (int) (ww / aspect));
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            int a;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: a = 0; getParent().requestDisallowInterceptTouchEvent(true); break;
                case MotionEvent.ACTION_MOVE: a = 1; break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: a = 2; break;
                default: return true;
            }
            long now = SystemClock.uptimeMillis();
            if (a == 1 && now - lastMove < 33) return true;
            if (a == 1) lastMove = now;
            float fx = ev.getX() / Math.max(1, getWidth()), fy = ev.getY() / Math.max(1, getHeight());
            fx = Math.max(0f, Math.min(0.9999f, fx));
            fy = Math.max(0f, Math.min(0.9999f, fy));
            send(String.format(Locale.US, "fe.mouse %d %d %d %d", id, a, (int) (fx * 10000), (int) (fy * 10000)));
            return true;
        }
    }

    /** Visible part of a live view, in this view's coordinates. */
    private boolean liveRect(LiveView lv, RectF out) {
        if (!lv.isShown() || lv.getWidth() <= 0) return false;
        Rect vis = new Rect();
        if (!lv.getGlobalVisibleRect(vis)) return false;
        int[] mine = new int[2];                  /* global rects are relative to the window */
        getLocationInWindow(mine);
        out.set(vis.left - mine[0], vis.top - mine[1], vis.right - mine[0], vis.bottom - mine[1]);
        return out.width() > 2 && out.height() > 2;
    }

    private void syncMirrors() {
        if (lives.isEmpty() || getWidth() <= 0) return;
        int[] mine = new int[2];
        getLocationInWindow(mine);
        for (LiveView lv : lives) {
            String key;
            RectF vis = new RectF();
            if (liveRect(lv, vis)) {
                int[] at = new int[2];
                lv.getLocationInWindow(at);
                /* the whole box sets the scale; only its visible part is cut out of the menu */
                float bx = at[0] - mine[0], by = at[1] - mine[1];
                float bw = lv.getWidth(), bh = lv.getHeight();
                key = String.format(Locale.US, "%d %d %d %d",
                    (int) (bx / getWidth() * 10000), (int) (by / getHeight() * 10000),
                    (int) ((bx + bw) / getWidth() * 10000), (int) ((by + bh) / getHeight() * 10000));
            } else key = "0 0 0 0";
            String prev = mirrorSent.get(lv.id);
            if (!key.equals(prev)) {
                mirrorSent.put(lv.id, key);
                send("fe.mirror " + lv.id + " " + key);
            }
        }
    }

    @Override public void draw(Canvas c) {
        if (lives.isEmpty()) { super.draw(c); return; }
        c.save();
        RectF r = new RectF();
        for (LiveView lv : lives) {
            if (!liveRect(lv, r)) continue;
            if (Build.VERSION.SDK_INT >= 26) c.clipOutRect(r);
            else clipOutOld(c, r);
        }
        super.draw(c);
        c.restore();
    }

    @SuppressWarnings("deprecation")
    private static void clipOutOld(Canvas c, RectF r) {
        c.clipRect(r, android.graphics.Region.Op.DIFFERENCE);
    }

    /* ------------------------------------------------------------------ */
    /*  Small helpers                                                     */
    /* ------------------------------------------------------------------ */

    private TextView label(String s, float sizeDp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp));
        t.setTypeface(bold ? condensed : regular);
        t.setIncludeFontPadding(false);
        return t;
    }

    private static void setText(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private GradientDrawable bg(int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    private void tap(final View v, final String action) {
        v.setClickable(true);
        v.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                View f = findFocus();
                if (f instanceof EditText) f.clearFocus();       /* commits a field being edited */
                send(action);
            }
        });
        v.setOnTouchListener(new OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) view.animate().alpha(0.6f).setDuration(60).start();
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)
                    view.animate().alpha(view.isEnabled() ? 1f : 0.45f).setDuration(120).start();
                return false;
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    /** Switch (check box) or radio dot. */
    private final class Toggle extends View {
        private final boolean radio;
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Toggle(Context c, boolean radio) { super(c); this.radio = radio; }

        void set(boolean v) { if (v != on) { on = v; invalidate(); } }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (radio) {
                float r = Math.min(w, h) / 2f;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, unit * 2));
                p.setColor(on ? C_CYAN : C_MUTED);
                c.drawCircle(w / 2f, h / 2f, r - unit * 2, p);
                if (on) {
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(w / 2f, h / 2f, r * 0.45f, p);
                }
                return;
            }
            float r = h / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? 0xFF1F7F88 : 0xFF1A2C31);
            c.drawRoundRect(0, 0, w, h, r, r, p);
            p.setColor(on ? C_BRIGHT : C_MUTED);
            float cx = on ? w - r : r;
            c.drawCircle(cx, r, r - unit * 4, p);
        }
    }
}
