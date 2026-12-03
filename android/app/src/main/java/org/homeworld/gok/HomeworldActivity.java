package org.homeworld.gok;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import org.libsdl.app.SDLActivity;

/**
 * Homeworld for Android. Subclasses SDLActivity to load the native engine and
 * lays the touch HUD over the game view:
 *
 *   top-left     game menu + selection summary (count, types, health)
 *   top-right    Build / Research / Launch, RU, Sensors Manager, Pause
 *   left         control groups 1-4 (tap: select, hold: assign) and "+"
 *   bottom-right action cluster: MOVE (primary), ATK, GRD, FRM, DCK, TAC
 *   move mode    banner, altitude slider, Cancel / Confirm move
 *
 * Selection and camera are direct-touch gestures handled natively
 * (src/SDL/gok_touch.c). The HUD polls a native snapshot of the game state and
 * is hidden in menus and the front-end.
 */
public class HomeworldActivity extends SDLActivity {

    /* SDL_keycode.h values. "Scancode" keys are SDLK_SCANCODE_MASK | scancode. */
    private static final int SDLK_TAB    = 9;
    private static final int SDLK_ESCAPE = 27;
    private static final int SDLK_SPACE  = ' ';
    private static final int SDLK_LCTRL  = (1 << 30) | 224;
    private static final int SDLK_F2     = (1 << 30) | 59;   /* tactics: evasive    */
    private static final int SDLK_F3     = (1 << 30) | 60;   /* tactics: neutral    */
    private static final int SDLK_F4     = (1 << 30) | 61;   /* tactics: aggressive */

    private static final int TAP_NORMAL = 0, TAP_ATTACK = 1, TAP_GUARD = 2;

    /* Palette (matches the design). */
    private static final int C_TEXT      = 0xFFE6EBF2;
    private static final int C_MUTED     = 0xFFA9B6C8;
    private static final int C_BORDER    = 0xFF2A3444;
    private static final int C_PANEL     = 0xD10E131C;   /* 82% */
    private static final int C_AMBER     = 0xFFF2A541;
    private static final int C_AMBER_INK = 0xFF1A1206;
    private static final int C_CYAN      = 0xFF5CC8E6;
    private static final int C_CYAN_INK  = 0xFF061418;
    private static final int C_ENEMY     = 0xFFFF8A3D;
    private static final int C_ENEMY_INK = 0xFF1A0E06;

    public native void nativeInjectSDLKey(int sdlKey, boolean down);
    public native void nativeInjectSDLMouseButton(int sdlBtn, boolean down);
    public native void nativeMoveShips();
    public native void nativeMoveConfirm();
    public native void nativeMoveCancel();
    public native void nativeSetMoveAltitude(float frac);
    public native void nativeSetTapMode(int mode);
    public native boolean nativeIsInMenu();
    public native String nativeGetHudState();

    private float density = 1f;
    private final Handler ui = new Handler();
    private boolean destroyed = false;

    /* HUD views */
    private FrameLayout hud;
    private View topLeft, groupRail, cluster, hintPill;
    private View moveBanner, altitudePanel, moveCancel, moveConfirm;
    private TextView selCount, selSummary, ruText;
    private View healthFill;
    private ImageView pauseIcon;
    private final List<TextView> groupButtons = new ArrayList<TextView>();
    private TextView atkButton, grdButton;
    private AltitudeSlider altitudeSlider;

    /* HUD state */
    private String lastHud = null;
    private boolean inMenu = true, moveMode = false, paused = false;
    private int groupMask = 0, activeGroup = 0, tapMode = TAP_NORMAL;
    private boolean hintShown = false;

    /* Keys held down by the HUD, released when it hides or the app pauses so
       nothing stays stuck. Main thread only. */
    private final HashSet<Integer> heldKeys = new HashSet<Integer>();

    /* LAN multiplayer: Android drops inbound UDP broadcast unless a
       MulticastLock is held (needed for LAN game discovery). */
    private WifiManager.MulticastLock multicastLock = null;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            pollHud();
            ui.postDelayed(this, 150);
        }
    };

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2", "main" };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        /* Game data was installed by LauncherActivity before we got here. */
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;

        Window w = getWindow();
        if (w != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                /* ALWAYS: in landscape the camera hole-punch sits on a long edge. */
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                w.setAttributes(lp);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            w.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                w.setDecorFitsSystemWindows(false);
            }
            applyImmersiveFlags();
        }

        if (mLayout != null) {
            if (mSurface != null) {
                ViewGroup.LayoutParams slp = mSurface.getLayoutParams();
                if (slp != null) {
                    slp.width  = ViewGroup.LayoutParams.MATCH_PARENT;
                    slp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    mSurface.setLayoutParams(slp);
                }
            }
            buildHud();
            applyVisibility();
            ui.postDelayed(poll, 500);
        }

        /* The native tap mode can outlive a re-created Activity: resync it. */
        try { nativeSetTapMode(tapMode); } catch (Throwable ignored) { }

        acquireMulticastLock();
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wifi = (WifiManager)
                getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("gok-lan");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception e) {
            Log.e("GoK", "Failed to acquire MulticastLock", e);
        }
    }

    @Override
    protected void onPause() {
        releaseHeldKeys();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (multicastLock != null && multicastLock.isHeld()) {
            multicastLock.release();
        }
        super.onDestroy();
    }

    private void applyImmersiveFlags() {
        Window w = getWindow();
        if (w == null) return;
        w.getDecorView().setSystemUiVisibility(
              View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveFlags();
    }

    /* ------------------------------------------------------------------ */
    /*  Input helpers                                                      */
    /* ------------------------------------------------------------------ */

    private void keyDown(int key) {
        if (!heldKeys.add(key)) return;
        try { nativeInjectSDLKey(key, true); } catch (Throwable t) { Log.e("GoK", "inject", t); }
    }

    private void keyUp(int key) {
        if (!heldKeys.remove(key)) return;
        try { nativeInjectSDLKey(key, false); } catch (Throwable t) { Log.e("GoK", "inject", t); }
    }

    /** Press and release a key, the release a moment later so the engine sees
     *  them in separate frames. */
    private void tapKey(final int key) {
        keyDown(key);
        ui.postDelayed(new Runnable() { @Override public void run() { keyUp(key); } }, 60);
    }

    /** Ctrl + key (control-group assignment). */
    private void tapCtrlKey(final int key) {
        keyDown(SDLK_LCTRL);
        keyDown(key);
        ui.postDelayed(new Runnable() { @Override public void run() {
            keyUp(key);
            keyUp(SDLK_LCTRL);
        } }, 60);
    }

    private void releaseHeldKeys() {
        Integer[] held = heldKeys.toArray(new Integer[0]);
        for (Integer k : held) keyUp(k);
    }

    private void setTapMode(int mode) {
        tapMode = mode;
        try { nativeSetTapMode(mode); } catch (Throwable ignored) { }
        styleToggles();
    }

    /* ------------------------------------------------------------------ */
    /*  HUD construction                                                   */
    /* ------------------------------------------------------------------ */

    private int dp(float v) { return Math.round(v * density); }

    private GradientDrawable panelBg(int fill, int stroke, float radiusDp, boolean dashed) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(radiusDp));
        g.setColor(fill);
        if (dashed) g.setStroke(dp(1), stroke, dp(4), dp(3));
        else        g.setStroke(dp(1), stroke);
        return g;
    }

    private GradientDrawable circleBg(int fill, int stroke, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private FrameLayout.LayoutParams at(int w, int h, int gravity, int x, int y) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, gravity);
        if ((gravity & Gravity.RIGHT) == Gravity.RIGHT) lp.rightMargin = x; else lp.leftMargin = x;
        if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) lp.bottomMargin = y; else lp.topMargin = y;
        return lp;
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
    }

    private ImageView icon(int res, int color, int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setImageTintList(ColorStateList.valueOf(color));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    /** Square icon button with the panel look. */
    private FrameLayout iconButton(int res, String description, View.OnClickListener l) {
        FrameLayout b = new FrameLayout(this);
        b.setBackground(panelBg(C_PANEL, C_BORDER, 12, false));
        ImageView iv = icon(res, C_TEXT, 20);
        b.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        b.setContentDescription(description);
        b.setClickable(true);
        b.setOnClickListener(withHaptics(l));
        return b;
    }

    private View.OnClickListener withHaptics(final View.OnClickListener l) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                l.onClick(v);
            }
        };
    }

    private View.OnClickListener keyClick(final int key) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) { tapKey(key); }
        };
    }

    private void buildHud() {
        hud = new FrameLayout(this);
        /* The container never consumes touches: empty areas fall through to
           the game surface underneath. */
        mLayout.addView(hud, new android.widget.RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTopLeft();
        buildTopRight();
        buildGroupRail();
        buildCluster();
        buildHint();
        buildMoveMode();
    }

    private void buildTopLeft() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        row.addView(iconButton(R.drawable.ic_hud_menu, "Game menu", keyClick(SDLK_ESCAPE)),
            new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(14), 0, dp(14), 0);
        pill.setBackground(panelBg(C_PANEL, C_BORDER, 12, false));
        selCount = label("", 15, C_AMBER, true);
        selSummary = label("", 12, C_MUTED, false);
        selSummary.setMaxWidth(dp(260));
        selSummary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        FrameLayout healthBar = new FrameLayout(this);
        healthBar.setBackground(panelBg(C_BORDER, C_BORDER, 2, false));
        healthFill = new View(this);
        healthFill.setBackground(panelBg(C_CYAN, C_CYAN, 2, false));
        healthBar.addView(healthFill, new FrameLayout.LayoutParams(0, dp(4)));
        pill.addView(selCount);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.leftMargin = dp(10);
        pill.addView(selSummary, sl);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(dp(60), dp(4));
        hl.leftMargin = dp(10);
        pill.addView(healthBar, hl);

        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        pl.leftMargin = dp(8);
        row.addView(pill, pl);
        topLeft = pill;   /* the summary pill hides when nothing is selected */

        hud.addView(row, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44),
            Gravity.TOP | Gravity.LEFT, dp(20), dp(14)));
    }

    private TextView pillText(String text, View.OnClickListener l) {
        TextView t = label(text, 13, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setClickable(true);
        t.setOnClickListener(withHaptics(l));
        return t;
    }

    private void buildTopRight() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        /* Managers: Build (B), Research (R), Launch (L). */
        LinearLayout managers = new LinearLayout(this);
        managers.setOrientation(LinearLayout.HORIZONTAL);
        managers.setBackground(panelBg(C_PANEL, C_BORDER, 12, false));
        managers.addView(pillText("Build", keyClick('b')),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        managers.addView(pillText("Research", keyClick('r')),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        managers.addView(pillText("Launch", keyClick('l')),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        row.addView(managers);

        LinearLayout ru = new LinearLayout(this);
        ru.setOrientation(LinearLayout.HORIZONTAL);
        ru.setGravity(Gravity.CENTER_VERTICAL);
        ru.setPadding(dp(14), 0, dp(14), 0);
        ru.setBackground(panelBg(C_PANEL, C_BORDER, 12, false));
        TextView ruLabel = label("RU", 11, C_MUTED, false);
        ruLabel.setLetterSpacing(0.08f);
        ruText = label("0", 16, C_TEXT, true);
        ru.addView(ruLabel);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.leftMargin = dp(8);
        ru.addView(ruText, rl);
        LinearLayout.LayoutParams rul = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        rul.leftMargin = dp(8);
        row.addView(ru, rul);

        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(44), dp(44));
        bl.leftMargin = dp(8);
        row.addView(iconButton(R.drawable.ic_hud_sensors, "Sensors manager", keyClick(SDLK_SPACE)), bl);

        FrameLayout pause = iconButton(R.drawable.ic_hud_pause, "Pause", keyClick('p'));
        pauseIcon = (ImageView) pause.getChildAt(0);
        LinearLayout.LayoutParams pl2 = new LinearLayout.LayoutParams(dp(44), dp(44));
        pl2.leftMargin = dp(8);
        row.addView(pause, pl2);

        hud.addView(row, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44),
            Gravity.TOP | Gravity.RIGHT, dp(20), dp(14)));
    }

    private void buildGroupRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= 4; i++) {
            final int n = i;
            final TextView b = label(String.valueOf(n), 15, C_TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            b.setLongClickable(true);
            b.setContentDescription("Control group " + n);
            b.setOnClickListener(withHaptics(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    activeGroup = n;
                    tapKey('0' + n);                 /* select (twice: focus) */
                    styleGroups();
                }
            }));
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    activeGroup = n;
                    tapCtrlKey('0' + n);             /* assign the selection */
                    styleGroups();
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(44));
            if (i > 1) lp.topMargin = dp(8);
            rail.addView(b, lp);
            groupButtons.add(b);
        }
        TextView add = label("+", 20, C_MUTED, false);
        add.setGravity(Gravity.CENTER);
        add.setBackground(panelBg(Color.TRANSPARENT, 0xFF3A4658, 12, true));
        add.setClickable(true);
        add.setContentDescription("Assign selection to a new control group");
        add.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int n = 1; n <= 9; n++) {       /* first empty group */
                    if ((groupMask & (1 << (n - 1))) == 0) {
                        activeGroup = n;
                        tapCtrlKey('0' + n);
                        styleGroups();
                        return;
                    }
                }
            }
        }));
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(48), dp(44));
        al.topMargin = dp(8);
        rail.addView(add, al);

        groupRail = rail;
        styleGroups();
        hud.addView(rail, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.LEFT, dp(20), dp(74)));
    }

    private void styleGroups() {
        for (int i = 0; i < groupButtons.size(); i++) {
            int n = i + 1;
            TextView b = groupButtons.get(i);
            boolean used = (groupMask & (1 << i)) != 0;
            if (n == activeGroup && used) {
                b.setBackground(panelBg(0x29F2A541, C_AMBER, 12, false));
                b.setTextColor(C_AMBER);
            } else {
                b.setBackground(panelBg(C_PANEL, used ? 0xFF4A5A70 : C_BORDER, 12, false));
                b.setTextColor(used ? C_TEXT : 0xFF8592A5);
            }
        }
    }

    /** A round 56dp action button: short code over a small label. */
    private TextView actionButton(String shortName, String name, int rightDp, int bottomDp,
                                  FrameLayout parent, View.OnClickListener l) {
        TextView b = new TextView(this);
        android.text.SpannableString s =
            new android.text.SpannableString(shortName + "\n" + name.toUpperCase(java.util.Locale.ROOT));
        s.setSpan(new android.text.style.RelativeSizeSpan(0.62f), shortName.length() + 1, s.length(), 0);
        b.setText(s);
        b.setTextSize(13);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setIncludeFontPadding(false);
        b.setClickable(true);
        b.setContentDescription(name);
        if (l != null) b.setOnClickListener(withHaptics(l));
        parent.addView(b, at(dp(56), dp(56), Gravity.BOTTOM | Gravity.RIGHT, dp(rightDp), dp(bottomDp)));
        return b;
    }

    private void styleIdleAction(TextView b, boolean attackTint) {
        b.setBackground(circleBg(0xDB0E131C, attackTint ? 0xFF7A4424 : C_BORDER, 1));
        b.setTextColor(attackTint ? 0xFFFFB27D : C_TEXT);
    }

    private void styleToggles() {
        if (atkButton == null) return;
        if (tapMode == TAP_ATTACK) {
            atkButton.setBackground(circleBg(C_ENEMY, C_ENEMY, 2));
            atkButton.setTextColor(C_ENEMY_INK);
        } else {
            styleIdleAction(atkButton, true);
        }
        if (tapMode == TAP_GUARD) {
            grdButton.setBackground(circleBg(C_CYAN, C_CYAN, 2));
            grdButton.setTextColor(C_CYAN_INK);
        } else {
            styleIdleAction(grdButton, false);
        }
    }

    private void buildCluster() {
        FrameLayout c = new FrameLayout(this);

        atkButton = actionButton("ATK", "Attack", 124, 14, c, new View.OnClickListener() {
            @Override public void onClick(View v) { setTapMode(tapMode == TAP_ATTACK ? TAP_NORMAL : TAP_ATTACK); }
        });
        grdButton = actionButton("GRD", "Guard", 112, 82, c, new View.OnClickListener() {
            @Override public void onClick(View v) { setTapMode(tapMode == TAP_GUARD ? TAP_NORMAL : TAP_GUARD); }
        });
        TextView frm = actionButton("FRM", "Formation", 60, 150, c, keyClick(SDLK_TAB));
        TextView dck = actionButton("DCK", "Dock", 0, 108, c, keyClick('d'));
        final TextView tac = actionButton("TAC", "Tactics", 168, 140, c, null);
        tac.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) { showTactics(tac); }
        }));
        styleIdleAction(frm, false);
        styleIdleAction(dck, false);
        styleIdleAction(tac, false);
        styleToggles();

        /* MOVE: the primary action. */
        LinearLayout move = new LinearLayout(this);
        move.setOrientation(LinearLayout.VERTICAL);
        move.setGravity(Gravity.CENTER);
        move.setBackground(circleBg(C_AMBER, C_AMBER, 2));
        move.addView(icon(R.drawable.ic_hud_move, C_AMBER_INK, 26));
        TextView ml = label("MOVE", 13, C_AMBER_INK, true);
        LinearLayout.LayoutParams mll = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mll.topMargin = dp(2);
        move.addView(ml, mll);
        move.setClickable(true);
        move.setContentDescription("Move");
        move.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { nativeMoveShips(); } catch (Throwable t) { Log.e("GoK", "move", t); }
            }
        }));
        c.addView(move, at(dp(88), dp(88), Gravity.BOTTOM | Gravity.RIGHT, dp(8), dp(8)));

        cluster = c;
        hud.addView(c, at(dp(224), dp(224), Gravity.BOTTOM | Gravity.RIGHT, dp(20), dp(16)));
    }

    private void showTactics(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, SDLK_F2, 0, "Evasive");
        menu.getMenu().add(0, SDLK_F3, 1, "Neutral");
        menu.getMenu().add(0, SDLK_F4, 2, "Aggressive");
        menu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                tapKey(item.getItemId());
                return true;
            }
        });
        menu.setOnDismissListener(new PopupMenu.OnDismissListener() {
            @Override public void onDismiss(PopupMenu m) { applyImmersiveFlags(); }
        });
        menu.show();
    }

    private void buildHint() {
        TextView t = label("Tap ship: select  ·  Drag: box select  ·  Hold: orders  ·  2 fingers: orbit / zoom",
            11, C_MUTED, false);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackground(panelBg(0xB30E131C, 0xFF222C3A, 999, false));
        hintPill = t;
        hud.addView(t, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, dp(16)));
        t.setVisibility(View.GONE);
    }

    private void buildMoveMode() {
        /* Banner */
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(16), dp(10), dp(16), dp(10));
        banner.setBackground(panelBg(0xE60E131C, 0xFF5B4220, 14, false));
        TextView title = label("MOVE", 14, C_AMBER, true);
        title.setLetterSpacing(0.06f);
        banner.addView(title);
        TextView sub = label("Drag on the plane to aim  ·  slider sets altitude", 12, 0xFFC3CDDA, false);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.leftMargin = dp(12);
        banner.addView(sub, sl);
        moveBanner = banner;
        hud.addView(banner, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(14)));

        /* Altitude slider on the right edge */
        LinearLayout alt = new LinearLayout(this);
        alt.setOrientation(LinearLayout.VERTICAL);
        alt.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView al = label("ALT", 10, C_MUTED, false);
        al.setLetterSpacing(0.08f);
        alt.addView(al);
        altitudeSlider = new AltitudeSlider(this);
        altitudeSlider.setContentDescription("Altitude");
        LinearLayout.LayoutParams asl = new LinearLayout.LayoutParams(dp(56), 0, 1f);
        asl.topMargin = dp(8);
        alt.addView(altitudeSlider, asl);
        altitudePanel = alt;
        FrameLayout.LayoutParams apl = new FrameLayout.LayoutParams(dp(56),
            ViewGroup.LayoutParams.MATCH_PARENT, Gravity.RIGHT);
        apl.rightMargin = dp(24);
        apl.topMargin = dp(70);
        apl.bottomMargin = dp(96);
        hud.addView(alt, apl);

        /* Cancel (bottom-left) */
        LinearLayout cancel = new LinearLayout(this);
        cancel.setOrientation(LinearLayout.HORIZONTAL);
        cancel.setGravity(Gravity.CENTER_VERTICAL);
        cancel.setPadding(dp(20), 0, dp(20), 0);
        cancel.setBackground(panelBg(0xE60E131C, C_BORDER, 14, false));
        cancel.addView(icon(R.drawable.ic_hud_close, C_TEXT, 18));
        TextView cl = label("Cancel", 14, C_TEXT, true);
        LinearLayout.LayoutParams cll = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cll.leftMargin = dp(8);
        cancel.addView(cl, cll);
        cancel.setClickable(true);
        cancel.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { nativeMoveCancel(); } catch (Throwable t) { Log.e("GoK", "cancel", t); }
            }
        }));
        moveCancel = cancel;
        hud.addView(cancel, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52),
            Gravity.BOTTOM | Gravity.LEFT, dp(20), dp(16)));

        /* Confirm (bottom-right) */
        LinearLayout confirm = new LinearLayout(this);
        confirm.setOrientation(LinearLayout.HORIZONTAL);
        confirm.setGravity(Gravity.CENTER_VERTICAL);
        confirm.setPadding(dp(24), 0, dp(24), 0);
        confirm.setBackground(panelBg(C_AMBER, C_AMBER, 14, false));
        confirm.addView(icon(R.drawable.ic_hud_check, C_AMBER_INK, 18));
        TextView ok = label("Confirm move", 15, C_AMBER_INK, true);
        LinearLayout.LayoutParams okl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okl.leftMargin = dp(8);
        confirm.addView(ok, okl);
        confirm.setClickable(true);
        confirm.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { nativeMoveConfirm(); } catch (Throwable t) { Log.e("GoK", "confirm", t); }
            }
        }));
        moveConfirm = confirm;
        hud.addView(confirm, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52),
            Gravity.BOTTOM | Gravity.RIGHT, dp(20), dp(16)));
    }

    /* ------------------------------------------------------------------ */
    /*  State polling                                                      */
    /* ------------------------------------------------------------------ */

    private void pollHud() {
        String s;
        try { s = nativeGetHudState(); }
        catch (Throwable t) { s = null; }
        if (s == null || s.equals(lastHud)) return;
        lastHud = s;

        /* inMenu|paused|moveMode|numSelected|healthPct|RU|groupMask|summary */
        String[] f = s.split("\\|", 8);
        if (f.length < 7) return;
        boolean wasMenu = inMenu, wasMove = moveMode;
        inMenu   = !"0".equals(f[0]);
        paused   = "1".equals(f[1]);
        moveMode = "1".equals(f[2]);
        int numSel = parse(f[3]);
        int health = parse(f[4]);
        int ru     = parse(f[5]);
        int groups = parse(f[6]);
        String summary = f.length > 7 ? f[7] : "";

        if (inMenu && !wasMenu) releaseHeldKeys();
        if (moveMode && !wasMove) altitudeSlider.reset();
        if (!inMenu && wasMenu && !hintShown) {
            hintShown = true;
            hintPill.setVisibility(View.VISIBLE);
            ui.postDelayed(new Runnable() { @Override public void run() {
                hintPill.setVisibility(View.GONE);
            } }, 10000);
        }

        selCount.setText(numSel + " selected");
        selSummary.setText(summary);
        ViewGroup.LayoutParams hl = healthFill.getLayoutParams();
        hl.width = dp(60) * Math.max(0, Math.min(100, health)) / 100;
        healthFill.setLayoutParams(hl);
        int hc = health < 35 ? C_ENEMY : C_CYAN;
        healthFill.setBackground(panelBg(hc, hc, 2, false));
        ruText.setText(String.format(java.util.Locale.US, "%,d", ru));
        pauseIcon.setImageResource(paused ? R.drawable.ic_hud_play : R.drawable.ic_hud_pause);
        ((View) pauseIcon.getParent()).setContentDescription(paused ? "Resume" : "Pause");
        if (groups != groupMask) {
            groupMask = groups;
            styleGroups();
        }
        topLeft.setVisibility(numSel > 0 ? View.VISIBLE : View.INVISIBLE);
        applyVisibility();
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private void applyVisibility() {
        if (hud == null) return;
        if (inMenu) {
            hud.setVisibility(View.GONE);
            return;
        }
        hud.setVisibility(View.VISIBLE);
        int game = moveMode ? View.GONE : View.VISIBLE;
        int move = moveMode ? View.VISIBLE : View.GONE;
        cluster.setVisibility(game);
        groupRail.setVisibility(game);
        ((View) topLeft.getParent()).setVisibility(game);
        if (moveMode) hintPill.setVisibility(View.GONE);
        moveBanner.setVisibility(move);
        altitudePanel.setVisibility(move);
        moveCancel.setVisibility(move);
        moveConfirm.setVisibility(move);
    }

    /* ------------------------------------------------------------------ */
    /*  Vertical altitude slider (-1 .. +1, centre = on the disk plane)    */
    /* ------------------------------------------------------------------ */

    private final class AltitudeSlider extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float value = 0f;        /* -1 bottom .. +1 top */
        private float lastSent = 0f;

        AltitudeSlider(Context c) {
            super(c);
            setBackground(panelBg(0xDB0E131C, C_BORDER, 28, false));
        }

        void reset() {
            value = 0f;
            lastSent = 0f;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float top = dp(18), bottom = getHeight() - dp(18);
            float mid = (top + bottom) / 2f;
            float y = mid - value * (bottom - top) / 2f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(4));
            paint.setColor(C_BORDER);
            canvas.drawLine(cx, top, cx, bottom, paint);
            paint.setColor(C_CYAN);
            canvas.drawLine(cx, mid, cx, y, paint);
            paint.setStrokeWidth(dp(2));
            paint.setColor(C_MUTED);
            canvas.drawLine(cx - dp(8), mid, cx + dp(8), mid, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF070A10);
            canvas.drawCircle(cx, y, dp(10), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setColor(C_CYAN);
            canvas.drawCircle(cx, y, dp(10), paint);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                getParent().requestDisallowInterceptTouchEvent(true);
                float top = dp(18), bottom = getHeight() - dp(18);
                float mid = (top + bottom) / 2f, half = (bottom - top) / 2f;
                float v = half > 0 ? (mid - ev.getY()) / half : 0f;
                if (Math.abs(v) < 0.06f) v = 0f;                 /* snap to the plane */
                value = Math.max(-1f, Math.min(1f, v));
                invalidate();
                if (Math.abs(value - lastSent) >= 0.01f || (value == 0f && lastSent != 0f)) {
                    lastSent = value;
                    try { nativeSetMoveAltitude(value); } catch (Throwable ignored) { }
                }
                return true;
            }
            if (a == MotionEvent.ACTION_UP) {
                performClick();
                return true;
            }
            return a == MotionEvent.ACTION_CANCEL;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
