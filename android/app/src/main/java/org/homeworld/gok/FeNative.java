package org.homeworld.gok;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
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
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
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
import java.util.Random;

/**
 * Native front-end menus.
 *
 * The engine still runs its own menu screens (all the game logic lives in
 * their callbacks), but nothing of their look is kept: every screen is laid
 * out again here, from what its controls are (buttons, check boxes, radio
 * groups, sliders, lists, text fields) and which label belongs to which
 * control. Taps become real clicks on the engine control; sliders, lists,
 * text fields and the team colours are set directly (FEFlow.c feUiAction,
 * ColPick.c cpUiSet).
 *
 * Look: space backdrop with a slowly turning Kharak, the main menu as a
 * "GAME MENU" window on the right, every other screen as a framed window
 * (title bar, section tabs, "SECTION//" groups of label / control rows,
 * cancel and accept at the bottom). Pop-ups are smaller windows.
 */
final class FeNative extends FrameLayout {

    interface Sender { void send(String action); }

    static final int C_HEAD      = 0xFFD5E0E2;
    static final int C_TEXT      = 0xFFC3CFD1;
    static final int C_MUTED     = 0xFF8C9DA1;
    static final int C_DIM       = 0xFF5F7074;
    static final int C_LINE      = 0xFF8FA2A6;
    static final int C_LINE_DIM  = 0xFF34464B;
    static final int C_WIN       = 0xF2060C10;
    static final int C_CELL      = 0xFF24505A;
    static final int C_CELL_HI   = 0xFF3B7C89;
    static final int C_CELL_DARK = 0xFF0C181D;
    static final int C_RUST      = 0xFF8E2C10;
    static final int C_RUST_HI   = 0xFFB23A16;
    static final int C_SCRIM     = 0x8C000000;

    /** One engine control, in the engine's logical pixels. */
    private static final class El {
        int id, screen;
        char k;
        final RectF r = new RectF();
        int st, fh, just, val, max, sel = -1;
        String name = "", text = "";
        List<String> items;
        boolean used;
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
    }

    private interface Binder { void bind(El e); }

    private final float unit;
    private final Sender sender;
    private String structKey = "";
    private final Map<Integer, Binder> binders = new HashMap<Integer, Binder>();
    private float logicalW = 1, logicalH = 1;
    private boolean game;
    private final Typeface condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
    private final Typeface condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    /* team colours (colour picker screens) */
    private int cpMode, cpBase = 0xFF6303, cpStripe = 0xFFFFFF;
    private final int[][] cpPrev = new int[5][3];
    private final List<View> cpViews = new ArrayList<View>();

    private final Backdrop backdrop;
    private final FrameLayout layer;

    FeNative(Context c, float unit, Sender sender) {
        super(c);
        this.unit = unit;
        this.sender = sender;
        setClickable(true);                       /* the engine menus never see a touch */
        backdrop = new Backdrop(c);
        addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        layer = new FrameLayout(c);
        addView(layer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private int dp(float v) { return Math.round(v * unit); }

    private void send(String a) { sender.send(a); }

    /* ------------------------------------------------------------------ */
    /*  Snapshot                                                          */
    /* ------------------------------------------------------------------ */

    void clear() {
        if (structKey.isEmpty()) return;
        layer.removeAllViews();
        binders.clear();
        cpViews.clear();
        structKey = "";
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
            if (a.k == 'u') key.append(a.text.isEmpty() ? '0' : '1');   /* value or nothing: decided by text */
        }
        JSONObject cp = o.optJSONObject("cp");
        if (cp != null) {
            cpMode = cp.optInt("mode");
            cpBase = cp.optInt("base");
            cpStripe = cp.optInt("stripe");
            JSONArray prev = cp.optJSONArray("prev");
            for (int i = 0; i < 5; i++) {
                JSONArray p = prev != null ? prev.optJSONArray(i) : null;
                cpPrev[i][0] = p != null ? p.optInt(0) : 0;
                cpPrev[i][1] = p != null ? p.optInt(1) : 0;
                cpPrev[i][2] = p != null ? p.optInt(2) : 0;
            }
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
        for (View v : cpViews) v.invalidate();
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace("&&", "\u0001").replace("&", "").replace('\u0001', '&').trim();
    }

    /* ------------------------------------------------------------------ */
    /*  Building                                                          */
    /* ------------------------------------------------------------------ */

    private final List<El> doneRadios = new ArrayList<El>();

    private void rebuild(List<int[]> screens, List<El> els) {
        doneRadios.clear();
        layer.removeAllViews();
        binders.clear();
        cpViews.clear();
        hideKeyboard();

        /* the top-most full screen is the page, anything above it a pop-up;
           over a running game everything is a pop-up */
        int base = -1;
        if (!game) {
            for (int i = screens.size() - 1; i >= 0; i--) {
                if (screens.get(i)[1] == 0) { base = i; break; }
            }
            if (base < 0) base = 0;
        }
        backdrop.setVisibility(game ? View.GONE : View.VISIBLE);
        backdrop.showLogo(false);
        backdrop.setVersion("");
        for (int i = Math.max(0, base); i < screens.size(); i++) {
            int index = screens.get(i)[0];
            List<El> mine = new ArrayList<El>();
            for (El e : els) if (e.screen == index) mine.add(e);
            if (i == base) {
                layer.addView(buildPage(mine), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            } else {
                View scrim = new View(getContext());
                scrim.setBackgroundColor(C_SCRIM);
                scrim.setClickable(true);
                layer.addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                layer.addView(buildDialog(mine), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
        }
    }


    /* ------------------------------------------------------------------ */
    /*  Labels and controls                                               */
    /* ------------------------------------------------------------------ */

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


    /* ------------------------------------------------------------------ */
    /*  Pages                                                             */
    /* ------------------------------------------------------------------ */

    private boolean cpScreen;
    private final Map<String, El> byName = new HashMap<String, El>();

    private void index(List<El> els) {
        byName.clear();
        cpScreen = false;
        for (El e : els) {
            if (!e.name.isEmpty()) byName.put(e.name, e);
            if (e.name.equals("CP_HueSaturation")) cpScreen = true;
        }
    }

    /** Buttons the native colour picker replaces. */
    private boolean cpHidden(El e) {
        if (!cpScreen) return false;
        String n = e.name;
        if (e.k == 'u') return n.startsWith("CP_") && !n.equals("CP_HueSaturation");
        return n.equals("CP_BaseColor") || n.equals("CP_StripeColor") || n.startsWith("CP_Previous");
    }

    private static boolean isQuit(El e) {
        String c = (e.caption + " " + e.name).toUpperCase(Locale.ROOT);
        return c.contains("QUIT") || c.contains("EXIT");
    }

    private View buildPage(List<El> els) {
        index(els);
        RectF bounds = new RectF(0, 0, logicalW, logicalH);
        associate(els);
        El title = takeTitle(els, bounds, 0.2f);

        /* only buttons (and texts / printed values): a menu, frames or not */
        boolean onlyButtons = true;
        int nButtons = 0;
        for (El e : els) {
            if (e.used || cpHidden(e)) continue;
            if (e.k == 'b' || e.k == 't') nButtons++;
            else if (e.k == 'u' ? e.minus != null : (e.k != 's' && e.k != 'p' && e.k != 'v')) { onlyButtons = false; break; }
        }
        if (onlyButtons && nButtons > 0) {
            List<El> btns = new ArrayList<El>(), other = new ArrayList<El>();
            for (El e : els) {
                if (e.used || cpHidden(e) || e.k == 'p' || e.k == 'v') continue;
                if (e.k == 'b' || e.k == 't') btns.add(e); else other.add(e);
            }
            return menuPage(title, btns, new ArrayList<El>(), other);
        }

        List<El> loose = new ArrayList<El>();
        List<Card> cards = cards(els, bounds, loose);

        /* buttons outside every card: bottom bar or section tabs / menu */
        List<El> footer = new ArrayList<El>(), tabs = new ArrayList<El>(), rest = new ArrayList<El>();
        List<El> free = new ArrayList<El>();
        for (El e : loose) {
            if (e.used || cpHidden(e)) continue;
            if (e.k == 'b' || e.k == 't') {
                if (e.cy() > logicalH * 0.80f) footer.add(e); else free.add(e);
            } else rest.add(e);
        }
        boolean menu = cards.isEmpty() && !hasControls(rest);
        if (menu) return menuPage(title, free, footer, rest);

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

        LinearLayout win = window();
        String titleText = title != null ? title.text : "";
        String section = "";
        for (El b : tabs) if (b.name.isEmpty()) section = b.caption;
        if (titleText.isEmpty() && !section.isEmpty()) { titleText = section; section = ""; }
        win.addView(titleBar(titleText.isEmpty() ? "HOMEWORLD" : titleText));
        if (!section.isEmpty() || tabs.size() > 1) {
            TextView sub = label((section.isEmpty() ? titleText : section).toUpperCase(Locale.ROOT) + "//", 13, C_MUTED, true);
            sub.setLetterSpacing(0.08f);
            sub.setPadding(dp(18), dp(10), dp(18), dp(6));
            win.addView(sub);
        }
        if (tabs.size() > 1) {
            sortReading(tabs);
            win.addView(tabRow(tabs));
        }

        if (!rest.isEmpty()) {
            Card c = new Card();
            c.r.set(rest.get(0).r);
            for (El e : rest) { c.items.add(e); c.r.union(e.r); }
            cards.add(c);
        }
        ScrollView scroll = scroller();
        float winW = Math.min(widthDp() - 24, 1100);
        scroll.addView(columns(cards, winW), new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        win.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        if (!footer.isEmpty()) win.addView(footerBar(footer));

        FrameLayout holder = new FrameLayout(getContext());
        int pad = dp(widthDp() > 700 ? 18 : 8);
        holder.setPadding(pad, pad, pad, pad);
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(dp(winW), LayoutParams.MATCH_PARENT, Gravity.CENTER);
        holder.addView(win, wl);
        return holder;
    }

    /** Main menu and its sub-menus: a "GAME MENU" window on the right of Kharak. */
    private View menuPage(El title, List<El> free, List<El> footer, List<El> rest) {
        backdrop.showLogo(true);
        List<El> buttons = new ArrayList<El>(free);
        buttons.addAll(footer);
        sortReading(buttons);
        El quit = null;
        for (El b : buttons) if (isQuit(b)) quit = b;
        if (quit != null) buttons.remove(quit);

        LinearLayout win = window();
        View tb = titleBar(title != null ? title.text : "GAME MENU");
        ((TextView) ((LinearLayout) tb).getChildAt(0)).setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(18));
        win.addView(tb);
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(12));
        for (El b : buttons) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
            lp.bottomMargin = dp(5);
            TextView bt = button(b, false, true);
            bt.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(14));
            col.addView(bt, lp);
        }
        sortReading(rest);
        for (El e : rest) {
            if (e.k == 'u' && !e.text.isEmpty()) {             /* version number and the like */
                backdrop.setVersion(e.text.replace('\t', ' '));
                binders.put(e.id, new Binder() {
                    @Override public void bind(El x) { backdrop.setVersion(x.text.replace('\t', ' ')); }
                });
            } else if (e.k == 's') addItem(col, e, rest);
        }
        if (quit != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
            lp.topMargin = dp(16);
            TextView qt = button(quit, true, true);
            qt.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(14));
            col.addView(qt, lp);
        }
        ScrollView sv = scroller();
        sv.addView(col);
        win.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final int w = dp(Math.min(330, widthDp() * 0.36f));
        FrameLayout holder = new FrameLayout(getContext()) {
            @Override protected void onMeasure(int ws, int hs) {
                super.onMeasure(ws, hs);
            }
        };
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, LayoutParams.WRAP_CONTENT, Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        lp.rightMargin = dp(widthDp() * 0.06f);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(40);
        holder.addView(win, lp);
        return holder;
    }

    private View buildDialog(List<El> els) {
        index(els);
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
        for (El e : loose) {
            if (e.used || cpHidden(e)) continue;
            if (e.k == 'b' || e.k == 't') buttons.add(e); else other.add(e);
        }

        LinearLayout win = window();
        win.setClickable(true);
        win.addView(titleBar(title != null ? title.text : ""));
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(10), dp(16), dp(6));
        sortReading(other);
        for (El e : other) addItem(body, e, other);
        float maxW = Math.min(widthDp() * 0.92f, cards.size() > 1 ? 820 : 540);
        if (!cards.isEmpty()) body.addView(columns(cards, maxW - 32));
        ScrollView sv = scroller();
        sv.addView(body);
        win.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        sortReading(buttons);
        if (!buttons.isEmpty()) {
            boolean oneRow = buttons.size() <= 3;
            if (oneRow) {
                for (El b : buttons) if (Math.abs(b.cy() - buttons.get(0).cy()) > 8) { oneRow = false; break; }
            }
            if (oneRow) win.addView(footerBar(buttons));
            else {
                LinearLayout list = new LinearLayout(getContext());
                list.setOrientation(LinearLayout.VERTICAL);
                list.setPadding(dp(16), dp(4), dp(16), dp(14));
                for (El b : buttons) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
                    lp.topMargin = dp(6);
                    list.addView(button(b, isQuit(b), true), lp);
                }
                win.addView(list);
            }
        }
        final int w = dp(maxW);
        FrameLayout holder = new FrameLayout(getContext()) {
            @Override protected void onMeasure(int ws, int hs) {
                int maxH = (int) (MeasureSpec.getSize(hs) * 0.92f);
                super.onMeasure(ws, hs);
                View c = getChildAt(0);
                c.measure(MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(ws), w), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            }
        };
        holder.addView(win, new FrameLayout.LayoutParams(w, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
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

    /* ------------------------------------------------------------------ */
    /*  Window chrome                                                     */
    /* ------------------------------------------------------------------ */

    private LinearLayout window() {
        LinearLayout w = new LinearLayout(getContext());
        w.setOrientation(LinearLayout.VERTICAL);
        w.setBackground(bg(C_WIN, C_LINE_DIM, 2));
        return w;
    }

    /** Title, then a thin rule with a bright tick and small blocks, like the
        game's own window bars. */
    private View titleBar(String title) {
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(18), dp(12), dp(14), 0);
        TextView t = label(title.toUpperCase(Locale.ROOT), 22, C_HEAD, true);
        t.setLetterSpacing(0.08f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(t);
        View decor = new View(getContext()) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                float w = getWidth(), h = getHeight(), y = h / 2f, s = Math.max(1f, unit);
                p.setColor(C_LINE_DIM);
                c.drawRect(0, y - s / 2, w, y + s / 2, p);
                p.setColor(C_LINE);
                c.drawRect(0, y - s, Math.min(w, dp(90)), y + s, p);
                for (int i = 0; i < 3; i++) {
                    float x = w - dp(10) - i * dp(9);
                    c.drawRect(x - dp(5), y - dp(2.5f), x, y + dp(2.5f), p);
                }
            }
        };
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
        dl.topMargin = dp(6);
        bar.addView(decor, dl);
        return bar;
    }

    private ScrollView scroller() {
        ScrollView s = new ScrollView(getContext());
        s.setFillViewport(false);
        s.setOverScrollMode(View.OVER_SCROLL_NEVER);
        s.setVerticalScrollBarEnabled(true);
        return s;
    }

    /** Segmented section tabs; the current section has no action. */
    private View tabRow(List<El> tabs) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        boolean scroll = tabs.size() > 5 || widthDp() < 600;
        for (int i = 0; i < tabs.size(); i++) {
            final El e = tabs.get(i);
            final TextView c = label(e.caption.toUpperCase(Locale.ROOT), 14, C_TEXT, true);
            c.setGravity(Gravity.CENTER);
            c.setSingleLine(true);
            c.setPadding(dp(14), 0, dp(14), 0);
            final boolean current = e.name.isEmpty();
            if (!current) tap(c, "fe.tap " + e.id);
            binders.put(e.id, new Binder() {
                @Override public void bind(El x) {
                    boolean sel = current || (x.k == 't' && x.checked());
                    c.setBackground(bg(sel ? C_CELL_HI : C_CELL_DARK, sel ? C_LINE : C_LINE_DIM, 1));
                    c.setTextColor(sel ? C_HEAD : C_MUTED);
                    c.setAlpha(x.disabled() && !sel ? 0.45f : 1f);
                }
            });
            binders.get(e.id).bind(e);
            LinearLayout.LayoutParams lp = scroll
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40))
                : new LinearLayout.LayoutParams(0, dp(40), 1f);
            if (i > 0) lp.leftMargin = dp(3);
            row.addView(c, lp);
        }
        View out = row;
        if (scroll) {
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(getContext());
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(row);
            out = hs;
        }
        LinearLayout box = new LinearLayout(getContext());
        box.setPadding(dp(16), 0, dp(16), dp(8));
        box.addView(out, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /** Bottom bar: back / cancel teal on the left, the last (accept) rust on the right. */
    private View footerBar(List<El> buttons) {
        Collections.sort(buttons, new Comparator<El>() {
            @Override public int compare(El a, El b) { return Float.compare(a.r.left, b.r.left); }
        });
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(10), dp(14), dp(12));
        boolean narrow = widthDp() < 560;
        for (int i = 0; i < buttons.size(); i++) {
            El e = buttons.get(i);
            boolean primary = buttons.size() > 1 && i == buttons.size() - 1;
            TextView b = button(e, primary, false);
            b.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = narrow
                ? new LinearLayout.LayoutParams(0, dp(46), 1f)
                : new LinearLayout.LayoutParams(dp(190), dp(46));
            if (i > 0) lp.leftMargin = dp(8);
            if (!narrow && primary) bar.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1f));
            bar.addView(b, lp);
        }
        View rule = new View(getContext());
        rule.setBackgroundColor(C_LINE_DIM);
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(rule, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        box.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /** Sections in columns, keeping the designer's left-to-right order. */
    private View columns(List<Card> cards, float widthDp) {
        int n = Math.max(1, Math.min(cards.size(), (int) (widthDp / 420f)));
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        for (Card c : cards) { minX = Math.min(minX, c.r.centerX()); maxX = Math.max(maxX, c.r.centerX()); }
        List<List<Card>> cols = new ArrayList<List<Card>>();
        for (int i = 0; i < n; i++) cols.add(new ArrayList<Card>());
        for (Card c : cards) {
            int i = maxX - minX < 1 ? 0 : (int) ((c.r.centerX() - minX) / (maxX - minX + 0.001f) * n);
            cols.get(Math.max(0, Math.min(n - 1, i))).add(c);
        }
        for (int i = 0; i < n; i++) {
            if (!cols.get(i).isEmpty()) continue;
            int big = 0;
            for (int j = 0; j < n; j++) if (cols.get(j).size() > cols.get(big).size()) big = j;
            if (cols.get(big).size() > 1) cols.get(i).add(cols.get(big).remove(cols.get(big).size() - 1));
        }
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(8), dp(4), dp(8), dp(10));
        for (List<Card> col : cols) {
            if (col.isEmpty()) continue;
            Collections.sort(col, new Comparator<Card>() {
                @Override public int compare(Card a, Card b) { return Float.compare(a.r.top, b.r.top); }
            });
            LinearLayout v = new LinearLayout(getContext());
            v.setOrientation(LinearLayout.VERTICAL);
            for (Card c : col) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(10);
                v.addView(section(c), lp);
            }
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cl.leftMargin = dp(8);
            cl.rightMargin = dp(8);
            row.addView(v, cl);
        }
        return row;
    }

    private View section(Card c) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        if (!c.heading.isEmpty()) {
            TextView h = label(c.heading.toUpperCase(Locale.ROOT) + "//", 13, C_MUTED, true);
            h.setLetterSpacing(0.08f);
            h.setPadding(0, dp(8), 0, dp(6));
            box.addView(h);
        }
        List<El> items = new ArrayList<El>(c.items);
        sortReading(items);
        for (El e : items) addItem(box, e, items);
        return box;
    }

    /* ------------------------------------------------------------------ */
    /*  Controls: label on the left, teal value cell on the right         */
    /* ------------------------------------------------------------------ */

    private void addItem(LinearLayout into, El e, List<El> siblings) {
        if (e.used || cpHidden(e)) return;
        switch (e.k) {
            case 'b':
            case 't': {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
                lp.topMargin = dp(5);
                into.addView(button(e, false, true), lp);
                break;
            }
            case 'c':
                into.addView(checkRow(e), rowLp());
                break;
            case 'r': {
                if (doneRadios.contains(e)) break;
                List<El> group = new ArrayList<El>();
                for (El o : siblings) {
                    if (o.k == 'r' && o.name.equals(e.name) && !doneRadios.contains(o)) { group.add(o); doneRadios.add(o); }
                }
                into.addView(radioGroup(group), rowLp());
                break;
            }
            case 'H':
            case 'V':
                into.addView(slider(e), rowLp());
                break;
            case 'l':
                into.addView(list(e), rowLp());
                break;
            case 'e':
                into.addView(field(e), rowLp());
                break;
            case 'u':
                if (e.name.equals("CP_HueSaturation")) into.addView(colourPicker(), rowLp());
                else if (e.minus != null) into.addView(stepper(e), rowLp());
                else if (!e.text.isEmpty()) into.addView(valueRow(e), rowLp());
                /* text-less engine drawings (pictures, previews) have no native form */
                break;
            case 'v': {
                View l = new View(getContext());
                l.setBackgroundColor(C_LINE_DIM);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                lp.topMargin = dp(8);
                lp.bottomMargin = dp(8);
                into.addView(l, lp);
                break;
            }
            case 's': {
                boolean big = e.fh >= 16;
                final TextView t = label(e.text, big ? 16 : 14, big ? C_HEAD : C_MUTED, big);
                t.setSingleLine(false);
                t.setPadding(0, dp(4), 0, dp(4));
                if (e.just == 3) t.setGravity(Gravity.CENTER_HORIZONTAL);
                into.addView(t);
                binders.put(e.id, new Binder() { @Override public void bind(El x) { setText(t, x.text); } });
                break;
            }
            default:
                break;
        }
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(3);
        return lp;
    }

    /** Caption on the left half, control on the right half. */
    private LinearLayout row(String caption, View control, int controlH) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(46));
        row.setPadding(dp(10), dp(3), dp(3), dp(3));
        row.setBackground(bg(0x14FFFFFF, 0, 1));
        TextView t = label(caption, 15, C_TEXT, false);
        t.setSingleLine(false);
        t.setMaxLines(3);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tl.rightMargin = dp(10);
        row.addView(t, tl);
        row.addView(control, new LinearLayout.LayoutParams(0, controlH, 1.1f));
        return row;
    }

    private String captionOf(El e) {
        return e.caption.isEmpty() ? prettyName(e.name) : e.caption;
    }

    private TextView cell(String s) {
        TextView c = label(s, 15, C_HEAD, true);
        c.setGravity(Gravity.CENTER);
        c.setSingleLine(true);
        c.setEllipsize(TextUtils.TruncateAt.END);
        c.setPadding(dp(10), 0, dp(10), 0);
        c.setBackground(bg(C_CELL, 0, 1));
        return c;
    }

    /** Teal (or rust) block button; menu buttons have their text on the left. */
    private TextView button(final El e, final boolean rust, boolean leftText) {
        final TextView b = label(e.caption.toUpperCase(Locale.ROOT), 16, C_HEAD, true);
        b.setLetterSpacing(0.05f);
        b.setGravity(leftText ? Gravity.CENTER_VERTICAL | Gravity.START : Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(dp(16), 0, dp(16), 0);
        tap(b, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                boolean on = x.k == 't' && x.checked();
                int fill = rust ? (on ? C_RUST_HI : C_RUST) : (on ? C_CELL_HI : C_CELL);
                b.setBackground(bg(fill, on ? C_LINE : 0, 1));
                b.setAlpha(x.disabled() ? 0.4f : 1f);
                b.setEnabled(!x.disabled());
            }
        });
        binders.get(e.id).bind(e);
        return b;
    }

    private View checkRow(final El e) {
        final TextView v = cell("");
        final LinearLayout row = row(captionOf(e), v, dp(38));
        tap(row, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                boolean on = x.checked();
                setText(v, on ? "ON" : "OFF");
                v.setBackground(bg(on ? C_CELL_HI : C_CELL_DARK, on ? 0 : C_LINE_DIM, 1));
                v.setTextColor(on ? C_HEAD : C_MUTED);
                row.setAlpha(x.disabled() ? 0.45f : 1f);
                row.setEnabled(!x.disabled());
            }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    /** Short options side by side as segments, longer ones as a column. */
    private View radioGroup(List<El> group) {
        int chars = 0;
        for (El r : group) chars += captionOf(r).length();
        boolean across = group.size() <= 4 && chars <= (widthDp() > 700 ? 34 : 22);
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(across ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        for (int i = 0; i < group.size(); i++) {
            final El e = group.get(i);
            final TextView c = cell(captionOf(e).toUpperCase(Locale.ROOT));
            if (!across) c.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            tap(c, "fe.tap " + e.id);
            binders.put(e.id, new Binder() {
                @Override public void bind(El x) {
                    boolean on = x.checked();
                    c.setBackground(bg(on ? C_CELL_HI : C_CELL_DARK, on ? C_LINE : C_LINE_DIM, 1));
                    c.setTextColor(on ? C_HEAD : C_MUTED);
                    c.setAlpha(x.disabled() ? 0.45f : 1f);
                    c.setEnabled(!x.disabled());
                }
            });
            binders.get(e.id).bind(e);
            LinearLayout.LayoutParams lp = across
                ? new LinearLayout.LayoutParams(0, dp(42), 1f)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
            if (i > 0) { if (across) lp.leftMargin = dp(3); else lp.topMargin = dp(3); }
            box.addView(c, lp);
        }
        return box;
    }

    private View slider(final El e) {
        LinearLayout right = new LinearLayout(getContext());
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setBackground(bg(C_CELL_DARK, C_LINE_DIM, 1));
        final SeekBar bar = new SeekBar(getContext());
        bar.setMax(e.max);
        if (Build.VERSION.SDK_INT >= 21) {
            bar.setProgressTintList(ColorStateList.valueOf(C_CELL_HI));
            bar.setThumbTintList(ColorStateList.valueOf(C_HEAD));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(C_LINE_DIM));
        }
        right.addView(bar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        final TextView value = label("", 14, C_HEAD, true);
        value.setGravity(Gravity.CENTER);
        value.setBackground(bg(C_CELL, 0, 1));
        right.addView(value, new LinearLayout.LayoutParams(dp(54), LinearLayout.LayoutParams.MATCH_PARENT));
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
        String cap = captionOf(e);
        if (!e.minLabel.isEmpty() || !e.maxLabel.isEmpty())
            cap += "\n" + e.minLabel + (e.maxLabel.isEmpty() ? "" : " → " + e.maxLabel);
        final LinearLayout row = row(cap, right, dp(38));
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                if (bar.getMax() != x.max) bar.setMax(x.max);
                if (!tracking[0] && bar.getProgress() != x.val) bar.setProgress(x.val);
                value.setText(percent(bar.getProgress(), bar.getMax()));
                bar.setEnabled(!x.disabled());
                row.setAlpha(x.disabled() ? 0.45f : 1f);
            }
        });
        binders.get(e.id).bind(e);
        return row;
    }

    private static String percent(int v, int max) {
        return Math.round(100f * v / Math.max(1, max)) + "%";
    }

    private View list(final El e) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        if (!e.caption.isEmpty()) {
            TextView c = label(e.caption.toUpperCase(Locale.ROOT), 13, C_MUTED, true);
            c.setLetterSpacing(0.06f);
            c.setPadding(0, dp(6), 0, dp(4));
            box.addView(c);
        }
        final LinearLayout rows = new LinearLayout(getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        final ScrollView sv = new ScrollView(getContext());
        sv.setBackground(bg(C_CELL_DARK, C_LINE_DIM, 1));
        sv.setPadding(dp(3), dp(3), dp(3), dp(3));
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
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
                        lp.bottomMargin = dp(2);
                        rows.addView(row, lp);
                    }
                }
                for (int i = 0; i < rows.getChildCount() && i < items.size(); i++) {
                    View row = rows.getChildAt(i);
                    row.setBackground(bg(i == x.sel ? C_CELL_HI : C_CELL, 0, 1));
                }
            }
        });
        binders.get(e.id).bind(e);
        return box;
    }

    private View field(final El e) {
        final EditText ed = new EditText(getContext());
        ed.setSingleLine(true);
        ed.setTextColor(C_HEAD);
        ed.setHintTextColor(C_DIM);
        ed.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(15));
        ed.setTypeface(condensed);
        ed.setBackground(bg(C_CELL, C_LINE_DIM, 1));
        ed.setPadding(dp(10), 0, dp(10), 0);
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
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                if (!ed.hasFocus() && !x.text.equals(ed.getText().toString())) {
                    ed.setText(x.text);
                    sent[0] = x.text;
                }
                ed.setEnabled(!x.disabled());
            }
        });
        return row(captionOf(e), ed, dp(40));
    }

    /** What an engine region prints: caption on the left, value in a cell. */
    private View valueRow(final El e) {
        final TextView v = label("", 15, C_HEAD, true);
        v.setSingleLine(false);
        v.setMaxLines(3);
        View out;
        if (!e.caption.isEmpty()) {
            v.setGravity(Gravity.CENTER);
            v.setPadding(dp(10), dp(6), dp(10), dp(6));
            v.setBackground(bg(C_CELL, 0, 1));
            out = row(e.caption, v, LinearLayout.LayoutParams.WRAP_CONTENT);
        } else {
            v.setTextColor(C_TEXT);
            v.setPadding(dp(10), dp(6), dp(10), dp(6));
            out = v;
        }
        tap(out, "fe.tap " + e.id);
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) {
                String s = x.text.replace('\t', ' ').replaceAll(" {2,}", "  ").trim();
                setText(v, s.isEmpty() ? "—" : s);
            }
        });
        binders.get(e.id).bind(e);
        return out;
    }

    private View stepper(final El e) {
        LinearLayout ctl = new LinearLayout(getContext());
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        TextView minus = cell("◀");
        minus.setTextColor(C_HEAD);
        tap(minus, "fe.tap " + e.minus.id);
        ctl.addView(minus, new LinearLayout.LayoutParams(dp(46), LinearLayout.LayoutParams.MATCH_PARENT));
        final TextView v = cell("");
        v.setBackground(bg(C_CELL_DARK, C_LINE_DIM, 1));
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        vl.leftMargin = dp(3);
        vl.rightMargin = dp(3);
        ctl.addView(v, vl);
        TextView plus = cell("▶");
        tap(plus, "fe.tap " + e.plus.id);
        ctl.addView(plus, new LinearLayout.LayoutParams(dp(46), LinearLayout.LayoutParams.MATCH_PARENT));
        binders.put(e.id, new Binder() {
            @Override public void bind(El x) { setText(v, x.text.replace('\t', ' ').trim()); }
        });
        binders.get(e.id).bind(e);
        return row(captionOf(e), ctl, dp(40));
    }

    /* ------------------------------------------------------------------ */
    /*  Team colours                                                      */
    /* ------------------------------------------------------------------ */

    /** Base / stripe switch, hue-saturation pad with a brightness bar, a
        ship painted in both colours and the recent colour pairs. */
    private View colourPicker() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout modes = new LinearLayout(getContext());
        modes.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] mode = new TextView[2];
        String[] names = { "CP_BaseColor", "CP_StripeColor" };
        String[] caps = { "BASE COLOUR", "STRIPE COLOUR" };
        for (int i = 0; i < 2; i++) {
            final int m = i;
            final TextView c = new TextView(getContext()) {
                private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas cv) {
                    boolean on = cpMode == m;
                    float w = getWidth(), h = getHeight(), sw = Math.max(1f, unit);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(on ? C_CELL_HI : C_CELL_DARK);
                    cv.drawRect(0, 0, w, h, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(sw);
                    p.setColor(on ? C_LINE : C_LINE_DIM);
                    cv.drawRect(sw / 2, sw / 2, w - sw / 2, h - sw / 2, p);
                    p.setStyle(Paint.Style.FILL);
                    int want = on ? C_HEAD : C_MUTED;
                    if (getCurrentTextColor() != want) setTextColor(want);
                    super.onDraw(cv);
                    p.setColor(0xFF000000 | (m == 0 ? cpBase : cpStripe));
                    float s = h * 0.42f;
                    cv.drawRect(w - dp(10) - s, (h - s) / 2f, w - dp(10), (h + s) / 2f, p);
                }
            };
            c.setText(caps[i]);
            c.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(14));
            c.setTypeface(condensedBold);
            c.setGravity(Gravity.CENTER_VERTICAL);
            c.setPadding(dp(12), 0, dp(36), 0);
            c.setSingleLine(true);
            El btn = byName.get(names[i]);
            if (btn != null) tap(c, "fe.tap " + btn.id);
            else {
                c.setClickable(true);
                c.setOnClickListener(new OnClickListener() {
                    @Override public void onClick(View v) { cpMode = m; for (View x : cpViews) x.invalidate(); }
                });
            }
            mode[i] = c;
            cpViews.add(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) lp.leftMargin = dp(3);
            modes.addView(c, lp);
        }
        box.addView(modes);

        LinearLayout mid = new LinearLayout(getContext());
        mid.setOrientation(LinearLayout.HORIZONTAL);
        HsvPad pad = new HsvPad(getContext());
        cpViews.add(pad);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(0, dp(190), 1f);
        pl.topMargin = dp(6);
        mid.addView(pad, pl);
        ShipSwatch ship = new ShipSwatch(getContext());
        cpViews.add(ship);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(190), 0.8f);
        sl.topMargin = dp(6);
        sl.leftMargin = dp(6);
        mid.addView(ship, sl);
        box.addView(mid);

        LinearLayout prev = new LinearLayout(getContext());
        prev.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 5; i++) {
            final int n = i;
            View sw = new View(getContext()) {
                private final Paint p = new Paint();
                @Override protected void onDraw(Canvas c) {
                    float w = getWidth(), h = getHeight();
                    p.setColor(C_CELL_DARK);
                    c.drawRect(0, 0, w, h, p);
                    if (cpPrev[n][0] == 0) return;
                    p.setColor(0xFF000000 | cpPrev[n][1]);
                    c.drawRect(dp(3), dp(3), w - dp(3), h * 0.62f, p);
                    p.setColor(0xFF000000 | cpPrev[n][2]);
                    c.drawRect(dp(3), h * 0.62f, w - dp(3), h - dp(3), p);
                }
            };
            El btn = byName.get("CP_Previous" + i);
            if (btn != null) tap(sw, "fe.tap " + btn.id);
            cpViews.add(sw);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(4);
            prev.addView(sw, lp);
        }
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rl.topMargin = dp(6);
        box.addView(prev, rl);
        return box;
    }

    private int cpCurrent() { return 0xFF000000 | (cpMode != 0 ? cpStripe : cpBase); }

    /** Hue across, saturation down, brightness in the bar on the right. */
    private final class HsvPad extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bitmap field;
        private final float[] hsv = new float[3];
        private boolean dragging;
        private int target = -1;        /* 0 pad, 1 bar */
        private long lastSent;

        HsvPad(Context c) { super(c); }

        private float barW() { return dp(30); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            int fw = Math.max(1, (int) ((w - barW() - dp(8)) / 2)), fh = Math.max(1, h / 2);
            int[] px = new int[fw * fh];
            float[] t = new float[3];
            for (int y = 0; y < fh; y++) {
                for (int x = 0; x < fw; x++) {
                    t[0] = 360f * x / fw;
                    t[1] = 1f - (float) y / (fh - 1 > 0 ? fh - 1 : 1);
                    t[2] = 1f;
                    px[y * fw + x] = Color.HSVToColor(t);
                }
            }
            field = Bitmap.createBitmap(px, fw, fh, Bitmap.Config.ARGB_8888);
        }

        @Override protected void onDraw(Canvas c) {
            if (!dragging) Color.colorToHSV(cpCurrent(), hsv);
            float w = getWidth(), h = getHeight(), padW = w - barW() - dp(8);
            if (field != null) {
                p.setFilterBitmap(true);
                c.drawBitmap(field, null, new RectF(0, 0, padW, h), p);
            }
            /* brightness darkens the pad */
            p.setColor(Color.argb((int) ((1f - hsv[2]) * 200), 0, 0, 0));
            c.drawRect(0, 0, padW, h, p);
            float bx = padW + dp(8);
            float[] top = { hsv[0], hsv[1], 1f };
            p.setShader(new LinearGradient(0, 0, 0, h, Color.HSVToColor(top), 0xFF000000, Shader.TileMode.CLAMP));
            c.drawRect(bx, 0, w, h, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, unit));
            p.setColor(C_LINE_DIM);
            c.drawRect(0, 0, padW, h, p);
            c.drawRect(bx, 0, w, h, p);
            /* markers */
            float mx = hsv[0] / 360f * padW, my = (1f - hsv[1]) * h;
            p.setStrokeWidth(dp(2));
            p.setColor(0xFF000000);
            c.drawCircle(mx, my, dp(8), p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(mx, my, dp(6.5f), p);
            float vy = (1f - hsv[2]) * h;
            c.drawRect(bx - dp(2), vy - dp(3), w + dp(0), vy + dp(3), p);
            p.setStyle(Paint.Style.FILL);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            float w = getWidth(), h = getHeight(), padW = w - barW() - dp(8);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    Color.colorToHSV(cpCurrent(), hsv);
                    dragging = true;
                    target = ev.getX() > padW + dp(2) ? 1 : 0;
                    /* fall through */
                case MotionEvent.ACTION_MOVE: {
                    float x = Math.max(0, Math.min(1, ev.getX() / Math.max(1, padW)));
                    float y = Math.max(0, Math.min(1, ev.getY() / Math.max(1, h)));
                    if (target == 0) { hsv[0] = Math.min(359.9f, x * 360f); hsv[1] = 1f - y; }
                    else hsv[2] = 1f - y;
                    apply(false);
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    apply(true);
                    dragging = false;
                    return true;
                default:
                    return true;
            }
        }

        private void apply(boolean force) {
            int rgb = Color.HSVToColor(hsv) & 0xFFFFFF;
            if (cpMode != 0) cpStripe = rgb; else cpBase = rgb;
            for (View v : cpViews) if (v != this) v.invalidate();
            long now = SystemClock.uptimeMillis();
            if (!force && now - lastSent < 70) return;
            lastSent = now;
            send("fe.color " + (cpMode != 0 ? 1 : 0) + " " + rgb);
        }
    }

    /** A plain ship silhouette in the base colour with a stripe band. */
    private final class ShipSwatch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path hull = new Path(), band = new Path();

        ShipSwatch(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setShader(null);
            p.setColor(C_CELL_DARK);
            c.drawRect(0, 0, w, h, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, unit));
            p.setColor(C_LINE_DIM);
            c.drawRect(0, 0, w, h, p);
            p.setStyle(Paint.Style.FILL);
            float cx = w / 2f, cy = h / 2f, s = Math.min(w, h * 1.6f) * 0.42f;
            hull.reset();
            hull.moveTo(cx + s, cy);
            hull.lineTo(cx - s * 0.55f, cy - s * 0.42f);
            hull.lineTo(cx - s * 0.85f, cy - s * 0.2f);
            hull.lineTo(cx - s * 0.7f, cy);
            hull.lineTo(cx - s * 0.85f, cy + s * 0.2f);
            hull.lineTo(cx - s * 0.55f, cy + s * 0.42f);
            hull.close();
            int base = 0xFF000000 | cpBase, stripe = 0xFF000000 | cpStripe;
            p.setShader(new LinearGradient(0, cy - s * 0.45f, 0, cy + s * 0.45f,
                lighten(base, 0.35f), darken(base, 0.45f), Shader.TileMode.CLAMP));
            c.drawPath(hull, p);
            p.setShader(null);
            band.reset();
            band.moveTo(cx + s * 0.55f, cy - s * 0.06f);
            band.lineTo(cx - s * 0.6f, cy - s * 0.26f);
            band.lineTo(cx - s * 0.6f, cy - s * 0.14f);
            band.lineTo(cx + s * 0.55f, cy + s * 0.02f);
            band.close();
            p.setColor(stripe);
            c.drawPath(band, p);
            band.reset();
            band.moveTo(cx + s * 0.55f, cy + s * 0.06f);
            band.lineTo(cx - s * 0.6f, cy + s * 0.26f);
            band.lineTo(cx - s * 0.6f, cy + s * 0.14f);
            band.lineTo(cx + s * 0.55f, cy - s * 0.02f);
            band.close();
            c.drawPath(band, p);
            /* engine glow */
            p.setShader(new RadialGradient(cx - s * 0.72f, cy, s * 0.22f, 0xCC9FE3FF, 0x009FE3FF, Shader.TileMode.CLAMP));
            c.drawCircle(cx - s * 0.72f, cy, s * 0.22f, p);
            p.setShader(null);
        }
    }

    private static int lighten(int c, float f) {
        return Color.rgb((int) (Color.red(c) + (255 - Color.red(c)) * f),
            (int) (Color.green(c) + (255 - Color.green(c)) * f), (int) (Color.blue(c) + (255 - Color.blue(c)) * f));
    }

    private static int darken(int c, float f) {
        return Color.rgb((int) (Color.red(c) * (1 - f)), (int) (Color.green(c) * (1 - f)), (int) (Color.blue(c) * (1 - f)));
    }

    /* ------------------------------------------------------------------ */
    /*  Small helpers                                                     */
    /* ------------------------------------------------------------------ */

    private TextView label(String s, float sizeDp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp));
        t.setTypeface(bold ? condensedBold : condensed);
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

    /* ------------------------------------------------------------------ */
    /*  Backdrop: stars, nebula and a turning desert planet               */
    /* ------------------------------------------------------------------ */

    /**
     * The planet is shaded on the CPU: a procedural desert map (equirectangular,
     * wrapping in longitude) is looked up through a precomputed sphere
     * projection, so each frame is only a table walk over a ~280 px square,
     * scaled up with filtering. Lit from the right, so the left limb fades
     * into the night side, with a thin blue atmosphere rim and a halo.
     */
    private final class Backdrop extends View {
        private static final int TEX_W = 512, TEX_H = 256, SPH = 280;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private int[] tex;
        private int[] sphLat, sphLon, sphShade;   /* per sphere pixel; lat < 0 = outside */
        private int[] frame;
        private Bitmap planet, sky;
        private boolean logo;
        private String version = "";
        private final RectF dst = new RectF();
        private long start = SystemClock.uptimeMillis();
        private Thread builder;
        private volatile boolean ready;

        Backdrop(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_HARDWARE, null);
            builder = new Thread(new Runnable() {
                @Override public void run() { buildPlanet(); ready = true; postInvalidate(); }
            }, "kharak");
            builder.setPriority(Thread.MIN_PRIORITY);
            builder.start();
        }

        void showLogo(boolean v) { if (v != logo) { logo = v; invalidate(); } }

        void setVersion(String v) {
            if (v == null) v = "";
            if (!v.equals(version)) { version = v; invalidate(); }
        }

        /* --- planet texture ------------------------------------------------ */

        private float[] lattice;
        private static final int LN = 64;

        private float lat(int x, int y) {
            x = ((x % LN) + LN) % LN;
            y = Math.max(0, Math.min(LN - 1, y));
            return lattice[y * LN + x];
        }

        /** Value noise, periodic in x with period LN / f. */
        private float noise(float x, float y) {
            int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
            float fx = x - xi, fy = y - yi;
            fx = fx * fx * (3 - 2 * fx);
            fy = fy * fy * (3 - 2 * fy);
            float a = lat(xi, yi), b = lat(xi + 1, yi), c = lat(xi, yi + 1), d = lat(xi + 1, yi + 1);
            return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy;
        }

        private float fbm(float u, float v, int oct) {
            float sum = 0, amp = 0.5f, f = 4;
            for (int o = 0; o < oct; o++) {
                /* u in [0,1) wraps: the lattice period is LN, so scale by f <= LN */
                sum += amp * noise(u * f, v * f * 0.5f + o * 7.3f);
                f *= 2;
                amp *= 0.5f;
            }
            return sum;
        }

        private void buildPlanet() {
            Random r = new Random(1977);
            lattice = new float[LN * LN];
            for (int i = 0; i < lattice.length; i++) lattice[i] = r.nextFloat();
            int[] ramp = { 0xFF3A2414, 0xFF6B4226, 0xFF9C6B3C, 0xFFC4935A, 0xFFDDB57E, 0xFFEFD3A3 };
            tex = new int[TEX_W * TEX_H];
            for (int y = 0; y < TEX_H; y++) {
                float v = (float) y / TEX_H;
                float polar = Math.abs(v - 0.5f) * 2f;
                for (int x = 0; x < TEX_W; x++) {
                    float u = (float) x / TEX_W;
                    float h = fbm(u, v, 5);
                    float ridge = 1f - Math.abs(fbm(u + 0.37f, v + 0.21f, 4) * 2f - 1f);
                    float dunes = 0.5f + 0.5f * (float) Math.sin((u * 140 + h * 9) + v * 30);
                    float t = h * 0.7f + ridge * 0.25f + dunes * 0.06f - 0.12f;
                    t += polar * polar * 0.18f;                 /* paler, dustier poles */
                    t = Math.max(0, Math.min(0.999f, t));
                    float k = t * (ramp.length - 1);
                    int i0 = (int) k;
                    tex[y * TEX_W + x] = mix(ramp[i0], ramp[Math.min(ramp.length - 1, i0 + 1)], k - i0);
                }
            }
            /* sphere projection, lit from the right and slightly in front */
            float lx = 0.78f, ly = -0.28f, lz = 0.56f;
            float ll = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
            lx /= ll; ly /= ll; lz /= ll;
            float tilt = 0.32f, ct = (float) Math.cos(tilt), st = (float) Math.sin(tilt);
            sphLat = new int[SPH * SPH];
            sphLon = new int[SPH * SPH];
            sphShade = new int[SPH * SPH];
            float rad = SPH / 2f - 1;
            for (int y = 0; y < SPH; y++) {
                for (int x = 0; x < SPH; x++) {
                    int i = y * SPH + x;
                    float nx = (x + 0.5f - SPH / 2f) / rad, ny = (y + 0.5f - SPH / 2f) / rad;
                    float d2 = nx * nx + ny * ny;
                    if (d2 > 1f) { sphLat[i] = -1; continue; }
                    float nz = (float) Math.sqrt(1f - d2);
                    /* axial tilt: rotate about the view axis */
                    float tx = nx * ct - ny * st, ty = nx * st + ny * ct;
                    float latA = (float) Math.asin(Math.max(-1f, Math.min(1f, ty)));
                    float lonA = (float) Math.atan2(tx, nz);
                    sphLat[i] = Math.max(0, Math.min(TEX_H - 1, (int) ((latA / Math.PI + 0.5f) * TEX_H)));
                    sphLon[i] = (int) ((lonA / (2 * Math.PI) + 0.5f) * TEX_W * 16);   /* 1/16 texel */
                    float diff = nx * lx + ny * ly + nz * lz;
                    float light = Math.max(0f, diff);
                    light = (float) Math.pow(light, 0.75f) * 1.15f + 0.05f;
                    float limb = 0.75f + 0.25f * nz;                    /* limb darkening */
                    float edge = (float) Math.pow(1f - nz, 3f);         /* atmosphere scatter */
                    float rim = edge * Math.max(0f, diff + 0.25f) * 1.4f;
                    sphShade[i] = (Math.min(255, (int) (light * limb * 255)) << 8) | Math.min(255, (int) (rim * 255));
                }
            }
            frame = new int[SPH * SPH];
            planet = Bitmap.createBitmap(SPH, SPH, Bitmap.Config.ARGB_8888);
        }

        private int mix(int a, int b, float t) {
            int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
            int br = (b >> 16) & 255, bgc = (b >> 8) & 255, bb = b & 255;
            return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bgc - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
        }

        private void shadePlanet(float turn) {
            int off = (int) (turn * TEX_W * 16);
            int wrap = TEX_W * 16;
            for (int i = 0; i < frame.length; i++) {
                int la = sphLat[i];
                if (la < 0) { frame[i] = 0; continue; }
                int lo = ((sphLon[i] + off) % wrap + wrap) % wrap >> 4;
                int c = tex[la * TEX_W + lo];
                int s = sphShade[i];
                int light = s >> 8, rim = s & 255;
                int rr = (((c >> 16) & 255) * light >> 8) + (rim * 70 >> 8);
                int gg = (((c >> 8) & 255) * light >> 8) + (rim * 140 >> 8);
                int bb = ((c & 255) * light >> 8) + (rim * 230 >> 8);
                frame[i] = 0xFF000000 | (Math.min(255, rr) << 16) | (Math.min(255, gg) << 8) | Math.min(255, bb);
            }
            planet.setPixels(frame, 0, SPH, 0, 0, SPH, SPH);
        }

        /* --- sky ----------------------------------------------------------- */

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            if (w <= 0 || h <= 0) return;
            int sw = Math.max(1, w / 2), sh = Math.max(1, h / 2);
            sky = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(sky);
            c.drawColor(0xFF020407);
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            Random r = new Random(42);
            /* nebula: a few soft clouds, cold blue and a faint warm one */
            int[] cols = { 0x3A1E4E7A, 0x2A2A6A8A, 0x22704A30, 0x281A3050 };
            for (int i = 0; i < 9; i++) {
                float cx = sw * (0.35f + r.nextFloat() * 0.65f), cy = sh * r.nextFloat();
                float rad = Math.max(sw, sh) * (0.18f + r.nextFloat() * 0.3f);
                int col = cols[i % cols.length];
                q.setShader(new RadialGradient(cx, cy, rad, col, col & 0x00FFFFFF, Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, rad, q);
            }
            q.setShader(null);
            for (int i = 0; i < sw * sh / 900; i++) {
                float x = r.nextFloat() * sw, y = r.nextFloat() * sh;
                float b = r.nextFloat();
                int a = (int) (60 + 195 * b * b);
                q.setColor(Color.argb(a, 200 + r.nextInt(55), 210 + r.nextInt(45), 255));
                c.drawCircle(x, y, b > 0.96f ? 1.1f : 0.55f, q);
            }
        }

        /* --- frame --------------------------------------------------------- */

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (sky != null) {
                dst.set(0, 0, w, h);
                c.drawBitmap(sky, null, dst, p);
            } else c.drawColor(0xFF020407);

            float R = Math.min(h * 0.40f, w * 0.30f);
            float cx = logo ? w * 0.28f : w * 0.5f, cy = h * 0.56f;
            if (!logo) R = Math.min(h * 0.46f, w * 0.36f);

            /* halo */
            p.setShader(new RadialGradient(cx, cy, R * 1.25f,
                new int[] { 0x00000000, 0x00000000, 0x553C8CC8, 0x00285A8C },
                new float[] { 0f, 0.78f, 0.81f, 1f }, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, R * 1.25f, p);
            p.setShader(null);

            if (ready) {
                float turn = ((SystemClock.uptimeMillis() - start) % 240000L) / 240000f;
                shadePlanet(turn);
                dst.set(cx - R, cy - R, cx + R, cy + R);
                c.drawBitmap(planet, null, dst, p);
                postInvalidateDelayed(50);
            }

            if (logo) {
                float size = Math.min(h * 0.12f, w * 0.075f);
                p.setTextSize(size);
                p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
                p.setLetterSpacing(0.12f);
                float x = w * 0.05f, y = h * 0.06f + size;
                p.setShader(new LinearGradient(0, y - size, 0, y, 0xFFE8F6FF, 0xFF4F9FD6, Shader.TileMode.CLAMP));
                p.setShadowLayer(size * 0.35f, 0, 0, 0xCC2F86D8);
                c.drawText("HOMEWORLD", x, y, p);
                p.clearShadowLayer();
                p.setShader(null);
                p.setLetterSpacing(0f);
            }
            if (!version.isEmpty()) {
                p.setTypeface(condensed);
                p.setTextSize(dp(12));
                p.setColor(C_DIM);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(version, w - dp(14), h - dp(10), p);
                p.setTextAlign(Paint.Align.LEFT);
            }
        }
    }
}
