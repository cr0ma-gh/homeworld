package org.homeworld.gok;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Typeface;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * Repaints the engine's front-end screens (menus, options, in-game Esc menu,
 * dialogs) at the device's native resolution in the HUD's style.
 *
 * The engine sends every control of the screens on its stack with its
 * rectangle in logical pixels (gok_ui.c / feUiWrite). Buttons, check boxes,
 * labels and frames are drawn here, crisp; anything the engine draws itself
 * (lists, previews, text entry, sliders) is left as a see-through hole.
 * This view never consumes touches: they reach the engine at the same spot,
 * so every menu keeps its original behaviour.
 */
final class FeOverlay extends View {

    private static final int C_TEXT      = 0xFFCFE7EA;
    private static final int C_BRIGHT    = 0xFFF2F6F7;
    private static final int C_DIM       = 0xFF6F868B;
    private static final int C_CYAN      = 0xFF5FD3DE;
    private static final int C_LINE      = 0xFF2D6B74;
    private static final int C_FRAME     = 0xFF1E4A52;
    /* opaque: the engine's own (enlarged) copy of a screen must never ghost through */
    private static final int C_PANEL     = 0xFF061016;
    private static final int C_PANEL_SOFT= C_PANEL;     /* label backings must match the panel */
    /** Engine glyphs are enlarged by fontDrawScale (font.c); fontH arrives scaled. */
    private static final float FONT_SCALE = 1.30f;
    private static final int C_CELL      = 0xFF0A161B;
    private static final int C_SEL_FILL  = 0xFF123A41;

    private static final class Atom {
        char kind;
        final RectF r = new RectF();
        int state, fontH, color;
        String text;
        boolean inButton;          /* label drawn as part of a button */
        boolean overHole;
        boolean skip;              /* label over engine-drawn content: leave it */
        boolean clip;              /* engine-drawn area cut out of our panels */
        boolean tight;             /* frame that only hugs one button */
        int textW;                 /* engine's own width of the label */
        int screen;                /* index on the engine's screen stack */
        final RectF band = new RectF(); /* where the engine prints a label */
    }

    private final float unit;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Atom> atoms = new ArrayList<Atom>();
    private float logicalW = 1, logicalH = 1;
    private float pressX = -1, pressY = -1;
    private final RectF tmp = new RectF();

    private final Runnable clearPress = new Runnable() {
        @Override public void run() { pressX = pressY = -1; invalidate(); }
    };

    FeOverlay(Context c, float unit) {
        super(c);
        this.unit = unit;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, unit));
        text.setTypeface(Typeface.create("sans-serif-condensed-medium", Typeface.NORMAL));
        setClickable(false);
        setFocusable(false);
        setWillNotDraw(false);
    }

    /** Replace the screen description; arr is the snapshot's "atoms". */
    void set(int w, int h, JSONArray arr) {
        logicalW = Math.max(1, w);
        logicalH = Math.max(1, h);
        atoms.clear();
        List<Atom> texts = new ArrayList<Atom>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONArray e = arr.optJSONArray(i);
            if (e == null || e.length() < 9) continue;
            Atom a = new Atom();
            String k = e.optString(0);
            a.kind = k.isEmpty() ? 'h' : k.charAt(0);
            a.r.set((float) e.optDouble(1), (float) e.optDouble(2), (float) e.optDouble(3), (float) e.optDouble(4));
            a.state = e.optInt(5);
            a.fontH = e.optInt(6);
            a.color = 0xFF000000 | e.optInt(7);
            a.text = e.optString(8).replace("&&", "\u0001").replace("&", "").replace('\u0001', '&');
            a.textW = e.optInt(9, 0);
            a.screen = e.optInt(10, 0);
            if (a.r.width() <= 0 || a.r.height() <= 0) continue;
            if (a.kind == 's') {
                /* fontPrint(x, y0): the text sits at the top of its region */
                float fh = a.fontH > 0 ? a.fontH : a.r.height();
                int just = (a.state >> 4) & 3;
                float tw = Math.max(a.textW, 1);
                float x0 = just == 2 ? a.r.right - tw : just == 3 ? a.r.centerX() - tw / 2f : a.r.left;
                a.band.set(x0, a.r.top, x0 + tw, a.r.top + fh);
            }
            atoms.add(a);
            if (a.kind == 's') texts.add(a);
        }
        /* picture buttons with a caption become ordinary buttons */
        List<Atom> buttons = new ArrayList<Atom>();
        for (Atom a : atoms) {
            if (a.kind == 'b' && (a.state & 4) != 0) {
                boolean captioned = false;
                for (Atom t : texts) {
                    if (t.screen == a.screen && a.r.contains(t.r.centerX(), t.r.centerY())) { captioned = true; break; }
                }
                if (!captioned) a.kind = 'h';
            }
            if (a.kind == 'b' || a.kind == 't') buttons.add(a);
        }
        /* engine-drawn areas: cut out only if they don't straddle a button
           (art under a button stays under it) */
        for (Atom a : atoms) {
            if (a.kind != 'h') continue;
            a.clip = true;
            for (Atom b : buttons) {
                if (b.screen == a.screen && RectF.intersects(a.r, b.r) && !b.r.contains(a.r)) { a.clip = false; break; }
            }
        }
        for (Atom a : atoms) {
            if (a.kind == 'p') {
                for (Atom b : buttons) {      /* frame hugging one button: no second outline */
                    if (b.screen == a.screen && a.r.contains(b.r) && a.r.width() * a.r.height() < 1.8f * b.r.width() * b.r.height()) {
                        a.tight = true;
                        break;
                    }
                }
            }
            if (a.kind != 's') continue;
            float cx = a.r.centerX(), cy = a.r.centerY();
            for (Atom b : buttons) {
                if (b.screen == a.screen && b.r.contains(cx, cy)) { a.inButton = true; break; }
            }
            if (a.inButton) continue;
            for (Atom hl : atoms) {
                if (hl.kind != 'h' || !hl.clip || hl.screen != a.screen) continue;
                if (hl.r.contains(cx, cy)) { a.skip = true; break; }      /* the engine labels it */
                if (RectF.intersects(hl.r, a.band)) a.overHole = true;
            }
            /* a label touching engine-drawn content (slider captions...) is
               left to the engine: covering it would cover the control too */
            if (a.overHole) a.skip = true;
        }
        invalidate();
    }

    void clear() {
        if (atoms.isEmpty()) return;
        atoms.clear();
        invalidate();
    }

    /* ---- touches: show a press, then let the engine have the event ---- */

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && !atoms.isEmpty()) {
            pressX = ev.getX();
            pressY = ev.getY();
            invalidate();
            removeCallbacks(clearPress);
            postDelayed(clearPress, 220);
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) { return false; }

    /* ---- drawing ---- */

    private void map(RectF src, RectF dst) {
        float sx = getWidth() / logicalW, sy = getHeight() / logicalH;
        dst.set(src.left * sx, src.top * sy, src.right * sx, src.bottom * sy);
    }

    private boolean pressed(RectF px) {
        return pressX >= 0 && px.contains(pressX, pressY);
    }

    @Override protected void onDraw(Canvas c) {
        if (atoms.isEmpty()) return;
        /* screen by screen, bottom of the stack first, so a pop-up and its
           labels cover whatever lies under it */
        int top = 0;
        for (Atom a : atoms) top = Math.max(top, a.screen);
        for (int s = 0; s <= top; s++) drawScreen(c, s);
    }

    private void clipHole(Canvas c, RectF logical) {
        map(logical, tmp);
        if (Build.VERSION.SDK_INT >= 26) c.clipOutRect(tmp);
        else clipOutOld(c, tmp);
    }

    @SuppressWarnings("deprecation")
    private static void clipOutOld(Canvas c, RectF r) {
        c.clipRect(r, Region.Op.DIFFERENCE);
    }

    private void drawScreen(Canvas c, int screen) {
        float sy = getHeight() / logicalH;
        float radius = 6f * unit;

        /* panels and controls never cover what the engine draws itself */
        c.save();
        for (Atom a : atoms) {
            if (a.screen != screen) continue;
            if (a.kind == 'h' && a.clip) clipHole(c, a.r);
            else if (a.kind == 's' && a.skip && a.overHole) clipHole(c, a.band);
        }

        for (Atom a : atoms) {
            if (a.screen != screen) continue;
            map(a.r, tmp);
            switch (a.kind) {
                case 'o':
                case 'd':
                    fill.setColor(a.kind == 'o' ? C_PANEL : C_PANEL_SOFT);
                    c.drawRoundRect(tmp, radius * 1.5f, radius * 1.5f, fill);
                    stroke.setColor(C_FRAME);
                    c.drawRoundRect(tmp, radius * 1.5f, radius * 1.5f, stroke);
                    break;
                case 'p':
                    if (a.tight) {
                        fill.setColor(C_PANEL);
                        c.drawRoundRect(tmp, radius, radius, fill);
                        break;
                    }
                    if ((a.state & 64) != 0) {
                        fill.setColor(C_PANEL_SOFT);
                        c.drawRoundRect(tmp, radius, radius, fill);
                    }
                    if ((a.state & 128) != 0) {
                        stroke.setColor(C_FRAME);
                        c.drawRoundRect(tmp, radius, radius, stroke);
                    }
                    break;
                case 'v':
                    stroke.setColor(C_LINE);
                    if (tmp.width() >= tmp.height()) c.drawLine(tmp.left, tmp.centerY(), tmp.right, tmp.centerY(), stroke);
                    else c.drawLine(tmp.centerX(), tmp.top, tmp.centerX(), tmp.bottom, stroke);
                    break;
                case 'b':
                case 't': {
                    boolean on = (a.state & 1) != 0 && a.kind == 't';
                    boolean off = (a.state & 2) != 0;
                    boolean down = !off && pressed(tmp);
                    fill.setColor(down ? 0xFF1B5560 : on ? C_SEL_FILL : C_CELL);
                    c.drawRoundRect(tmp, radius, radius, fill);
                    stroke.setColor(on || down ? C_CYAN : off ? 0xFF15282C : C_FRAME);
                    c.drawRoundRect(tmp, radius, radius, stroke);
                    break;
                }
                case 'c':
                case 'r': {
                    boolean on = (a.state & 1) != 0;
                    boolean off = (a.state & 2) != 0;
                    float s = Math.min(tmp.height(), 18f * unit);
                    RectF box = new RectF(tmp.left, tmp.centerY() - s / 2f, tmp.left + s, tmp.centerY() + s / 2f);
                    fill.setColor(C_CELL);
                    stroke.setColor(off ? 0xFF15282C : on ? C_CYAN : C_LINE);
                    if (a.kind == 'r') {
                        c.drawOval(box, fill);
                        c.drawOval(box, stroke);
                        if (on) {
                            fill.setColor(C_CYAN);
                            box.inset(s * 0.28f, s * 0.28f);
                            c.drawOval(box, fill);
                        }
                    } else {
                        c.drawRoundRect(box, s * 0.2f, s * 0.2f, fill);
                        c.drawRoundRect(box, s * 0.2f, s * 0.2f, stroke);
                        if (on) {
                            Paint p = new Paint(stroke);
                            p.setColor(C_CYAN);
                            p.setStrokeWidth(Math.max(2f, s * 0.14f));
                            p.setStrokeCap(Paint.Cap.ROUND);
                            c.drawLine(box.left + s * 0.24f, box.top + s * 0.52f, box.left + s * 0.43f, box.top + s * 0.72f, p);
                            c.drawLine(box.left + s * 0.43f, box.top + s * 0.72f, box.left + s * 0.78f, box.top + s * 0.30f, p);
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        }
        c.restore();

        /* labels last: every backing first, so no backing hides a neighbour's text */
        float sx = getWidth() / logicalW;
        float pad = 2f * unit;
        fill.setColor(C_PANEL);
        for (Atom a : atoms) {
            if (a.screen != screen || a.kind != 's' || a.skip || a.inButton || a.text == null || a.text.isEmpty()) continue;
            /* hide the engine's own (enlarged) copy of this label */
            map(a.band, tmp);
            RectF back = new RectF(tmp);
            back.inset(-pad * 2f, -pad);
            back.bottom += pad;
            c.drawRect(back, fill);
        }
        for (Atom a : atoms) {
            if (a.screen != screen || a.kind != 's' || a.skip || a.text == null || a.text.isEmpty()) continue;
            Atom btn = a.inButton ? buttonAt(a.r.centerX(), a.r.centerY(), screen) : null;
            String[] lines = a.text.split("\n");
            float lineLogical = (a.fontH > 0 ? a.fontH : a.r.height()) / FONT_SCALE;   /* engine line pitch */
            float size = Math.max(6f, lineLogical * sy * 1.12f);
            text.setTextSize(size);
            float w = 0;
            for (String l : lines) w = Math.max(w, text.measureText(l));
            map(a.band, tmp);
            RectF area = new RectF();
            map(btn != null ? btn.r : a.band, area);
            float maxW = btn != null ? area.width() * 0.9f : Math.max(tmp.width(), a.r.width() * sx) * 1.05f;
            if (w > maxW) {
                size *= maxW / w;
                text.setTextSize(size);
            }
            Paint.FontMetrics fm = text.getFontMetrics();
            float pitch = lineLogical * sy;
            int just = btn != null ? 3 : (a.state >> 4) & 3;
            float cxText = btn != null ? area.centerX() : tmp.centerX();
            map(a.r, area);
            text.setColor(btn != null ? ((btn.state & 2) != 0 ? C_DIM : C_BRIGHT) : readable(a.color));
            for (int i = 0; i < lines.length; i++) {
                float lw = text.measureText(lines[i]);
                float x = just == 2 ? area.right - lw : just == 3 ? cxText - lw / 2f : area.left;
                float mid = tmp.top + pitch * (i + 0.5f);
                c.drawText(lines[i], x, mid - (fm.ascent + fm.descent) / 2f, text);
            }
        }
    }

    private Atom buttonAt(float x, float y, int screen) {
        for (Atom b : atoms) {
            if (b.screen == screen && (b.kind == 'b' || b.kind == 't') && b.r.contains(x, y)) return b;
        }
        return null;
    }

    /** Keep the menu's colour coding but make it legible on the dark panels. */
    private static int readable(int rgb) {
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        int max = Math.max(r, Math.max(g, b));
        if (max < 90) return C_TEXT;
        /* the stock front-end yellow/orange reads as the HUD's text colour */
        if (r > 180 && g > 120 && b < 90) return C_TEXT;
        return 0xFF000000 | rgb;
    }
}
