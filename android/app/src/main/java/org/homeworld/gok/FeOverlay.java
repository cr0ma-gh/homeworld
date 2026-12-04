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
    private static final int C_PANEL     = 0xF2061016;
    private static final int C_PANEL_SOFT= 0xE0061016;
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
            if (a.r.width() <= 0 || a.r.height() <= 0) continue;
            atoms.add(a);
            if (a.kind == 's') texts.add(a);
        }
        /* picture buttons with a caption become ordinary buttons */
        List<Atom> buttons = new ArrayList<Atom>();
        for (Atom a : atoms) {
            if (a.kind == 'b' && (a.state & 4) != 0) {
                boolean captioned = false;
                for (Atom t : texts) {
                    if (a.r.contains(t.r.centerX(), t.r.centerY())) { captioned = true; break; }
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
                if (RectF.intersects(a.r, b.r) && !b.r.contains(a.r)) { a.clip = false; break; }
            }
        }
        for (Atom a : atoms) {
            if (a.kind == 'p') {
                for (Atom b : buttons) {      /* frame hugging one button: no second outline */
                    if (a.r.contains(b.r) && a.r.width() * a.r.height() < 1.8f * b.r.width() * b.r.height()) {
                        a.tight = true;
                        break;
                    }
                }
            }
            if (a.kind != 's') continue;
            float cx = a.r.centerX(), cy = a.r.centerY();
            for (Atom b : buttons) {
                if (b.r.contains(cx, cy)) { a.inButton = true; break; }
            }
            for (Atom hl : atoms) {
                if (hl.kind != 'h' || !hl.clip) continue;
                if (hl.r.contains(cx, cy)) { a.skip = true; break; }      /* the engine labels it */
                if (RectF.intersects(hl.r, a.r)) a.overHole = true;
            }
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

    @SuppressWarnings("deprecation")
    @Override protected void onDraw(Canvas c) {
        if (atoms.isEmpty()) return;
        float sy = getHeight() / logicalH;
        float radius = 6f * unit;

        /* panels and controls never cover what the engine draws itself */
        c.save();
        for (Atom a : atoms) {
            if (a.kind != 'h' || !a.clip) continue;
            map(a.r, tmp);
            if (Build.VERSION.SDK_INT >= 26) c.clipOutRect(tmp);
            else c.clipRect(tmp, Region.Op.DIFFERENCE);
        }

        for (Atom a : atoms) {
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

        /* labels last, on top of everything */
        float sx = getWidth() / logicalW;
        for (Atom a : atoms) {
            if (a.kind != 's' || a.skip || a.text == null || a.text.isEmpty()) continue;
            map(a.r, tmp);
            String[] lines = a.text.split("\n");
            float size = Math.max(6f, Math.min(a.fontH > 0 ? a.fontH : a.r.height(), a.r.height() * 1.25f) * sy * 0.82f);
            text.setTextSize(size);
            float w = 0;
            for (String l : lines) w = Math.max(w, text.measureText(l));
            Atom btn = a.inButton ? buttonAt(a.r.centerX(), a.r.centerY()) : null;
            RectF area = tmp;
            if (btn != null) {
                area = new RectF();
                map(btn.r, area);
            }
            float maxW = btn != null ? area.width() * 0.92f : Math.max(tmp.width(), 1f) * 1.08f;
            if (w > maxW) {
                size *= maxW / w;
                text.setTextSize(size);
                w = maxW;
            }
            Paint.FontMetrics fm = text.getFontMetrics();
            float lineH = (fm.descent - fm.ascent);
            if (btn != null && lines.length > 1 && lineH * lines.length > area.height() * 0.9f) {
                size *= area.height() * 0.9f / (lineH * lines.length);
                text.setTextSize(size);
                fm = text.getFontMetrics();
                lineH = fm.descent - fm.ascent;
                w = 0;
                for (String l : lines) w = Math.max(w, text.measureText(l));
            }
            int just = btn != null ? 3 : (a.state >> 4) & 3;
            float first;
            if (btn != null) first = area.centerY() - lineH * lines.length / 2f - fm.ascent;
            else if (lines.length == 1) first = tmp.centerY() - (fm.ascent + fm.descent) / 2f;
            else first = tmp.top - fm.ascent;                 /* multi-line: flows down */
            float blockBottom = first + fm.descent + lineH * (lines.length - 1);
            float cxText = btn != null ? area.centerX() : tmp.centerX();
            float left = just == 2 ? tmp.right - w : just == 3 ? cxText - w / 2f : tmp.left;

            if (btn == null && !a.overHole) {
                /* hide the engine's own copy of this label, which may be wider */
                float ew = a.textW * sx;
                float eLeft = just == 2 ? tmp.right - ew : just == 3 ? tmp.centerX() - ew / 2f : tmp.left;
                fill.setColor(C_PANEL);
                float pad = 3f * unit;
                RectF back = new RectF(Math.min(Math.min(left, eLeft), tmp.left) - pad,
                                       Math.min(tmp.top, first + fm.ascent) - pad * 0.5f,
                                       Math.max(Math.max(left + w, eLeft + ew), tmp.right) + pad,
                                       Math.max(tmp.bottom, blockBottom) + pad * 0.5f);
                c.drawRoundRect(back, pad, pad, fill);
            }
            text.setColor(btn != null ? ((btn.state & 2) != 0 ? C_DIM : C_BRIGHT) : readable(a.color));
            for (int i = 0; i < lines.length; i++) {
                float lw = text.measureText(lines[i]);
                float x = just == 2 ? tmp.right - lw : just == 3 ? cxText - lw / 2f : tmp.left;
                c.drawText(lines[i], x, first + i * lineH, text);
            }
        }
    }

    private Atom buttonAt(float x, float y) {
        for (Atom b : atoms) {
            if ((b.kind == 'b' || b.kind == 't') && b.r.contains(x, y)) return b;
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
