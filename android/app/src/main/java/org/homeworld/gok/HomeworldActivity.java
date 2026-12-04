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
 * lays the touch HUD (v2, tactical layout) over the game view:
 *
 *   top          menu emblem, Fleet view / Mothership, RU, Build / Research / Launch
 *   left         Sensors, Pause, Help; tactics (aggressive / evasive / neutral)
 *   bottom-left  selection chips, formation bar
 *   bottom       camera disc (focus selection), hotkey groups 1-10
 *   bottom-right 6x2 command grid
 *   move mode    banner, altitude slider, Cancel / Confirm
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
    private static final int SDLK_LALT   = (1 << 30) | 226;
    private static final int SDLK_F1     = (1 << 30) | 58;    /* fleet view          */
    private static final int SDLK_F2     = (1 << 30) | 59;   /* tactics: evasive    */
    private static final int SDLK_F3     = (1 << 30) | 60;   /* tactics: neutral    */
    private static final int SDLK_F4     = (1 << 30) | 61;   /* tactics: aggressive */

    private static final int TAP_NORMAL = 0, TAP_ATTACK = 1, TAP_GUARD = 2;

    /* Native order ids (gok_touch.c GOK_CMD_*); formations are 0..6. */
    private static final int CMD_HARVEST = 10, CMD_RETIRE = 11, CMD_SCUTTLE = 12,
                             CMD_DOCK = 13, CMD_STOP = 14, CMD_LAUNCH = 15;

    /* Tactics values reported by the engine (TacticsType). */
    private static final int TAC_EVASIVE = 0, TAC_NEUTRAL = 1, TAC_AGGRESSIVE = 2;

    /* Palette (matches the v2 design). */
    private static final int C_TEXT      = 0xFFCFE7EA;
    private static final int C_BRIGHT    = 0xFFF2F6F7;
    private static final int C_MUTED     = 0xFF9FB8BD;
    private static final int C_DIM       = 0xFF8FA3A8;
    private static final int C_CYAN      = 0xFF5FD3DE;
    private static final int C_CYAN_SOFT = 0xFF9BE7EE;
    private static final int C_LINE      = 0xFF2D6B74;
    private static final int C_FRAME     = 0xFF1E4A52;
    private static final int C_CELL_EDGE = 0xFF16343A;
    private static final int C_PANEL     = 0xD1061016;   /* 82% */
    private static final int C_CELL      = 0xB3040A0E;
    private static final int C_SEL_FILL  = 0x295FD3DE;
    private static final int C_RED       = 0xFFE5533D;
    private static final int C_GREEN     = 0xFF4CCB5A;
    private static final int C_GREEN_INK = 0xFF04120A;
    private static final int C_INK       = 0xFF04070C;

    public native void nativeInjectSDLKey(int sdlKey, boolean down);
    public native void nativeInjectSDLMouseButton(int sdlBtn, boolean down);
    public native void nativeMoveShips();
    public native void nativeMoveConfirm();
    public native void nativeMoveCancel();
    public native void nativeSetMoveAltitude(float frac);
    public native void nativeSetTapMode(int mode);
    public native void nativeCommand(int cmd);
    public native void nativeSetCursorOnly(boolean on);
    public native void nativeCursorButton(int btn, boolean down);
    public native void nativeSetFxLevel(int level);
    public native boolean nativeIsInMenu();
    public native String nativeGetHudState();
    public native String nativeUiState();
    public native void nativeUiAction(String action);
    public native int[] nativeCpPreview();

    private float density = 1f;
    private float scale = 1f;       /* HUD laid out for 915x412 dp, shrunk to fit */
    private final Handler ui = new Handler();
    private ManagerPanels panels;
    private boolean destroyed = false;

    /* HUD views */
    private FrameLayout hud;
    private final List<View> gameViews = new ArrayList<View>();   /* hidden in move mode */
    private View hintPill, chipRow;
    private View moveBanner, altitudePanel, moveCancel, moveConfirm;
    private TextView ruText;
    private LinearLayout chips;
    private View healthFill;
    private ImageView pauseIcon;
    private final List<TextView> groupButtons = new ArrayList<TextView>();
    private final View[] tacticButtons = new View[3];
    private final View[] formationButtons = new View[7];
    private View atkCell, grdCell;
    private View cursorToggle, clickPad;
    private AltitudeSlider altitudeSlider;

    /* HUD state */
    private String lastHud = null;
    private boolean inMenu = true, moveMode = false, paused = false, cinema = false;
    private TextView subtitleView;
    private int groupMask = 0, activeGroup = 0, tapMode = TAP_NORMAL;
    private int tactics = -1, formation = -1;
    private boolean hintShown = false;
    private boolean cursorOnly = false;      /* finger moves the cursor only (saved) */
    private boolean lmbHeld = false;
    /* Graphics: 0 classic, 1 remastered, 2 + bloom, 3 + shadows (saved) */
    private int fxLevel = 3;
    /* HUD fades out after a few idle seconds; any touch brings it back (saved) */
    private static final long HUD_IDLE_MS = 5000;
    private boolean hudAutoHide = true;
    private boolean hudHidden = false;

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
            if (panels != null) panels.poll();
            ui.postDelayed(this, panels != null && panels.isOpen() ? 100 : 150);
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
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        density = dm.density;
        float longDp  = Math.max(dm.widthPixels, dm.heightPixels) / density;
        float shortDp = Math.min(dm.widthPixels, dm.heightPixels) / density;
        scale = Math.min(1f, Math.min(longDp / 915f, shortDp / 412f));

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
            panels = new ManagerPanels(this, mLayout, density * scale, new ManagerPanels.Bridge() {
                @Override public String state() { return nativeUiState(); }
                @Override public int[] cpPreview() {
                    try { return nativeCpPreview(); } catch (Throwable t) { return null; }
                }
                @Override public void action(String a) {
                    try { nativeUiAction(a); } catch (Throwable ignored) { }
                }
            });
            applyVisibility();
            ui.postDelayed(poll, 500);
        }

        /* The native modes can outlive a re-created Activity: resync them. */
        try { nativeSetTapMode(tapMode); } catch (Throwable ignored) { }
        try { nativeSetCursorOnly(cursorOnly); } catch (Throwable ignored) { }
        fxLevel = getSharedPreferences("hud", MODE_PRIVATE).getInt("fxLevel", 3);
        hudAutoHide = getSharedPreferences("hud", MODE_PRIVATE).getBoolean("autoHide", true);
        scheduleHudHide();
        try { nativeSetFxLevel(fxLevel); } catch (Throwable ignored) { }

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
        releaseClick();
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

    private void releaseHeldKeys() {
        Integer[] held = heldKeys.toArray(new Integer[0]);
        for (Integer k : held) keyUp(k);
    }

    /** Modifier + key (Ctrl: assign a group, Alt: focus the mothership). */
    private void tapModKey(final int mod, final int key) {
        keyDown(mod);
        keyDown(key);
        ui.postDelayed(new Runnable() { @Override public void run() {
            keyUp(key);
            keyUp(mod);
        } }, 60);
    }

    private void command(int cmd) {
        try { nativeCommand(cmd); } catch (Throwable t) { Log.e("GoK", "command", t); }
    }

    private void setTapMode(int mode) {
        tapMode = mode;
        try { nativeSetTapMode(mode); } catch (Throwable ignored) { }
        styleToggles();
    }

    /* ------------------------------------------------------------------ */
    /*  HUD construction                                                   */
    /* ------------------------------------------------------------------ */

    /** Layout unit: the design's px at 915x412 dp, scaled down on smaller screens. */
    private int dp(float v) { return Math.round(v * density * scale); }

    private GradientDrawable panelBg(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(radiusDp));
        g.setColor(fill);
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    /** A bottom-ruled strip (the thin line under the top tabs). */
    private android.graphics.drawable.Drawable ruleBg(int fill) {
        GradientDrawable line = new GradientDrawable();
        line.setColor(C_LINE);
        GradientDrawable body = new GradientDrawable();
        body.setColor(fill);
        android.graphics.drawable.LayerDrawable ld =
            new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] { line, body });
        ld.setLayerInset(1, 0, 0, 0, Math.max(1, dp(1)));
        return ld;
    }

    private FrameLayout.LayoutParams at(int w, int h, int gravity, int x, int y) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, gravity);
        if ((gravity & Gravity.RIGHT) == Gravity.RIGHT) lp.rightMargin = x; else lp.leftMargin = x;
        if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) lp.bottomMargin = y; else lp.topMargin = y;
        return lp;
    }

    private TextView label(String text, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(size));
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-condensed-medium" : "sans-serif-condensed",
            Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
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

    private View.OnClickListener cmdClick(final int cmd) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) { command(cmd); }
        };
    }

    /** Icon cell. tint = 0 keeps the drawable's own colours. */
    private FrameLayout cell(int res, int tint, int iconDp, String description,
                             View.OnClickListener l) {
        FrameLayout b = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        if (tint != 0) iv.setImageTintList(ColorStateList.valueOf(tint));
        b.addView(iv, new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        b.setContentDescription(description);
        b.setClickable(true);
        if (l != null) b.setOnClickListener(withHaptics(l));
        return b;
    }

    /** Framed strip that holds a row or column of cells. */
    private LinearLayout strip(boolean vertical) {
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        s.setPadding(dp(2), dp(2), dp(2), dp(2));
        s.setBackground(panelBg(C_PANEL, C_FRAME, 10));
        return s;
    }

    private void addCell(LinearLayout strip, View v, int w, int h, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(w), dp(h));
        if (strip.getChildCount() > 0) {
            if (strip.getOrientation() == LinearLayout.VERTICAL) lp.topMargin = dp(gap);
            else lp.leftMargin = dp(gap);
        }
        strip.addView(v, lp);
    }

    private void styleSelectable(View v, boolean on) {
        v.setBackground(on ? panelBg(C_SEL_FILL, C_CYAN, 8) : panelBg(Color.TRANSPARENT, 0, 8));
    }

    private void buildHud() {
        cursorOnly = getSharedPreferences("hud", MODE_PRIVATE).getBoolean("cursorOnly", false);
        hud = new FrameLayout(this);
        /* The container never consumes touches: empty areas fall through to
           the game surface underneath. */
        mLayout.addView(hud, new android.widget.RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTop();
        buildLeft();
        buildSelection();
        buildFormations();
        buildCameraAndGroups();
        buildCommandGrid();
        buildClickPad();
        buildHint();
        buildSubtitle();
        buildMoveMode();
    }

    private TextView tab(String text, View.OnClickListener l) {
        TextView t = label(text, 14, C_TEXT, true);
        t.setLetterSpacing(0.08f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setClickable(true);
        t.setOnClickListener(withHaptics(l));
        return t;
    }

    private LinearLayout tabStrip() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(ruleBg(0x99061016));
        return row;
    }

    private void buildTop() {
        /* Emblem: game menu */
        FrameLayout emblem = cell(R.drawable.ic_v2_emblem, C_CYAN, 38, "Game menu", keyClick(SDLK_ESCAPE));
        emblem.setBackground(panelBg(C_PANEL, C_FRAME, 12));
        emblem.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { showOptions(v); return true; }
        });
        hud.addView(emblem, at(dp(56), dp(56), Gravity.TOP | Gravity.LEFT, dp(12), dp(12)));
        gameViews.add(emblem);

        /* Camera views */
        LinearLayout left = tabStrip();
        left.addView(tab("FLEET VIEW", keyClick(SDLK_F1)),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        left.addView(tab("MOTHERSHIP", new View.OnClickListener() {
            @Override public void onClick(View v) { tapModKey(SDLK_LALT, 'm'); }
        }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        hud.addView(left, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40),
            Gravity.TOP | Gravity.LEFT, dp(78), dp(12)));
        gameViews.add(left);

        /* Resource units */
        LinearLayout ru = new LinearLayout(this);
        ru.setOrientation(LinearLayout.HORIZONTAL);
        ru.setGravity(Gravity.CENTER_VERTICAL);
        ru.setPadding(dp(14), 0, dp(14), 0);
        ru.setBackground(ruleBg(0x99061016));
        ImageView ruIcon = new ImageView(this);
        ruIcon.setImageResource(R.drawable.ic_v2_cmd_harvest);
        ru.addView(ruIcon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView ruLabel = label("RESOURCE UNITS", 13, C_MUTED, true);
        ruLabel.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.leftMargin = dp(10);
        ru.addView(ruLabel, rl);
        ruText = label("0", 16, C_BRIGHT, true);
        LinearLayout.LayoutParams rv = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rv.leftMargin = dp(10);
        ru.addView(ruText, rv);
        hud.addView(ru, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32),
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(12)));
        gameViews.add(ru);

        /* Managers: Build (B), Research (R), Launch (L) */
        LinearLayout right = tabStrip();
        right.addView(tab("BUILD", keyClick('b')),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        right.addView(tab("RESEARCH", keyClick('r')),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        right.addView(tab("LAUNCH", cmdClick(CMD_LAUNCH)),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        hud.addView(right, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40),
            Gravity.TOP | Gravity.RIGHT, dp(12), dp(12)));
        gameViews.add(right);
    }

    private void buildLeft() {
        /* Sensors / Pause / Help */
        LinearLayout rail = strip(true);
        addCell(rail, cell(R.drawable.ic_v2_sensors, C_CYAN, 26, "Sensors manager", keyClick(SDLK_SPACE)), 44, 44, 2);
        FrameLayout pause = cell(R.drawable.ic_hud_pause, C_CYAN, 22, "Pause", keyClick('p'));
        pauseIcon = (ImageView) pause.getChildAt(0);
        addCell(rail, pause, 44, 44, 2);
        cursorToggle = cell(R.drawable.ic_v2_cursor, C_CYAN, 24, "Cursor only", new View.OnClickListener() {
            @Override public void onClick(View v) { setCursorOnly(!cursorOnly); }
        });
        addCell(rail, cursorToggle, 44, 44, 2);
        hud.addView(rail, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.LEFT, dp(12), dp(72)));
        gameViews.add(rail);

        /* Tactics: aggressive (F4) / evasive (F2) / neutral (F3) */
        LinearLayout tac = strip(true);
        int[] icons = { R.drawable.ic_v2_tac_agg, R.drawable.ic_v2_tac_eva, R.drawable.ic_v2_tac_neu };
        String[] names = { "Aggressive tactics", "Evasive tactics", "Neutral tactics" };
        final int[] keys = { SDLK_F4, SDLK_F2, SDLK_F3 };
        final int[] values = { TAC_AGGRESSIVE, TAC_EVASIVE, TAC_NEUTRAL };
        for (int i = 0; i < 3; i++) {
            final int k = i;
            FrameLayout c = cell(icons[i], 0, 26, names[i], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tapKey(keys[k]);
                    tactics = values[k];          /* optimistic; the poll confirms */
                    styleTactics();
                }
            });
            tacticButtons[i] = c;
            addCell(tac, c, 44, 40, 2);
        }
        hud.addView(tac, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.LEFT, dp(12), dp(220)));
        gameViews.add(tac);
        styleTactics();
    }

    /** Long press on the emblem: graphics level and the gesture help. */
    private void showOptions(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        String[] names = { "Graphics: classic", "Graphics: remastered", "Graphics: remastered + bloom",
                           "Graphics: ultra (bloom + shadows)" };
        for (int i = 0; i < names.length; i++) {
            menu.getMenu().add(1, 100 + i, i, names[i]).setCheckable(true).setChecked(fxLevel == i);
        }
        menu.getMenu().setGroupCheckable(1, true, true);
        menu.getMenu().add(2, 201, 4, "Auto-hide HUD").setCheckable(true).setChecked(hudAutoHide);
        menu.getMenu().add(2, 200, 5, "Gesture help");
        menu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                int id = item.getItemId();
                if (id == 200) {
                    showHint();
                } else if (id == 201) {
                    hudAutoHide = !hudAutoHide;
                    getSharedPreferences("hud", MODE_PRIVATE).edit().putBoolean("autoHide", hudAutoHide).apply();
                    revealHud();
                } else if (id >= 100 && id <= 103) {
                    fxLevel = id - 100;
                    try { nativeSetFxLevel(fxLevel); } catch (Throwable ignored) { }
                    getSharedPreferences("hud", MODE_PRIVATE).edit().putInt("fxLevel", fxLevel).apply();
                }
                return true;
            }
        });
        menu.setOnDismissListener(new PopupMenu.OnDismissListener() {
            @Override public void onDismiss(PopupMenu m) { applyImmersiveFlags(); }
        });
        menu.show();
    }

    private void setCursorOnly(boolean on) {
        cursorOnly = on;
        try { nativeSetCursorOnly(on); } catch (Throwable ignored) { }
        getSharedPreferences("hud", MODE_PRIVATE).edit().putBoolean("cursorOnly", on).apply();
        if (!on) releaseClick();
        styleCursorToggle();
        applyVisibility();
        ((TextView) hintPill).setText(on ? HINT_CURSOR : HINT_DIRECT);
        showHint();
    }

    private void styleCursorToggle() {
        if (cursorToggle == null) return;
        styleSelectable(cursorToggle, cursorOnly);
        cursorToggle.setContentDescription(cursorOnly ? "Cursor only: on" : "Cursor only: off");
    }

    private void releaseClick() {
        if (!lmbHeld) return;
        lmbHeld = false;
        try { nativeCursorButton(1, false); } catch (Throwable ignored) { }
    }

    /** Left / right click at the cursor, shown in cursor-only mode. Left is
     *  press-and-hold: hold it and drag a finger to band-select. */
    private void buildClickPad() {
        LinearLayout pad = strip(false);
        final FrameLayout left = cell(R.drawable.ic_v2_click_left, C_CYAN, 26, "Left click (hold to drag)", null);
        left.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    lmbHeld = true;
                    styleSelectable(v, true);
                    try { nativeCursorButton(1, true); } catch (Throwable ignored) { }
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    styleSelectable(v, false);
                    releaseClick();
                    if (a == MotionEvent.ACTION_UP) v.performClick();
                }
                return true;
            }
        });
        addCell(pad, left, 64, 48, 2);
        addCell(pad, cell(R.drawable.ic_v2_click_right, C_CYAN, 26, "Right click: orders menu",
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { nativeCursorButton(3, true); } catch (Throwable ignored) { }
                }
            }), 64, 48, 2);
        clickPad = pad;
        hud.addView(pad, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.RIGHT, dp(12), dp(114)));
        /* not in gameViews: it also depends on cursorOnly */
    }

    private void styleTactics() {
        int[] values = { TAC_AGGRESSIVE, TAC_EVASIVE, TAC_NEUTRAL };
        for (int i = 0; i < 3; i++) styleSelectable(tacticButtons[i], tactics == values[i]);
    }

    /** Selection chips ("x10 Interceptor") with the fleet health under them. */
    private void buildSelection() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(4), dp(4), dp(4));
        box.setBackground(panelBg(C_PANEL, C_FRAME, 10));
        chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(chips, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        FrameLayout bar = new FrameLayout(this);
        bar.setBackground(panelBg(C_FRAME, 0, 2));
        healthFill = new View(this);
        healthFill.setBackground(panelBg(C_GREEN, 0, 2));
        bar.addView(healthFill, new FrameLayout.LayoutParams(0, dp(3)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        bl.topMargin = dp(4);
        box.addView(bar, bl);
        chipRow = box;
        hud.addView(box, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.LEFT, dp(68), dp(66)));
        gameViews.add(box);
    }

    private void setChips(String summary) {
        chips.removeAllViews();
        /* summary: "10 Interceptor \u00B7 7 Corvette +2 more" */
        String more = null;
        int plus = summary.lastIndexOf(" +");
        if (plus >= 0 && summary.endsWith(" more")) {
            more = summary.substring(plus + 1, summary.length() - 5).trim();
            summary = summary.substring(0, plus);
        }
        for (String part : summary.split("\u00B7")) {
            String p = part.trim();
            if (p.length() == 0) continue;
            int sp = p.indexOf(' ');
            String n = sp > 0 ? p.substring(0, sp) : p;
            String name = sp > 0 ? p.substring(sp + 1) : "";
            TextView chip = label(name.toUpperCase(java.util.Locale.ROOT) + "  \u00D7" + n, 13, C_TEXT, true);
            chip.setLetterSpacing(0.04f);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(10), 0, dp(10), 0);
            chip.setMaxWidth(dp(150));
            chip.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            chip.setBackground(panelBg(0x145FD3DE, C_LINE, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            if (chips.getChildCount() > 0) lp.leftMargin = dp(6);
            chips.addView(chip, lp);
        }
        if (more != null) {
            TextView m = label(more, 13, C_MUTED, true);
            m.setGravity(Gravity.CENTER_VERTICAL);
            m.setPadding(dp(8), 0, dp(4), 0);
            chips.addView(m, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        }
    }

    private void buildFormations() {
        LinearLayout bar = strip(false);
        int[] icons = { R.drawable.ic_v2_frm_delta, R.drawable.ic_v2_frm_broad, R.drawable.ic_v2_frm_x,
                        R.drawable.ic_v2_frm_claw, R.drawable.ic_v2_frm_wall, R.drawable.ic_v2_frm_sphere,
                        R.drawable.ic_v2_frm_custom };
        String[] names = { "Delta formation", "Broad formation", "X formation", "Claw formation",
                           "Wall formation", "Sphere formation", "Custom formation" };
        for (int i = 0; i < 7; i++) {
            final int f = i;
            FrameLayout c = cell(icons[i], C_CYAN, 26, names[i], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    command(f);
                    formation = f;                /* optimistic; the poll confirms */
                    styleFormations();
                }
            });
            formationButtons[i] = c;
            addCell(bar, c, 38, 44, 2);
        }
        hud.addView(bar, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.LEFT, dp(12), dp(10)));
        gameViews.add(bar);
        styleFormations();
    }

    private void styleFormations() {
        for (int i = 0; i < 7; i++) styleSelectable(formationButtons[i], formation == i);
    }

    private void buildCameraAndGroups() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(8), dp(4), dp(8), dp(6));
        col.setBackground(panelBg(0xCC061016, C_FRAME, 10));

        CameraDisc disc = new CameraDisc(this);
        disc.setContentDescription("Sensors manager");
        disc.setClickable(true);
        disc.setOnClickListener(withHaptics(keyClick(SDLK_SPACE)));
        col.addView(disc, new LinearLayout.LayoutParams(dp(156), dp(56)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 1; i <= 10; i++) {
            final int n = i;
            final int key = '0' + (n % 10);
            final TextView b = label(String.valueOf(n), 17, C_DIM, true);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            b.setLongClickable(true);
            b.setContentDescription("Hotkey group " + n);
            b.setOnClickListener(withHaptics(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    activeGroup = n;
                    tapKey(key);                     /* select (twice: focus) */
                    styleGroups();
                }
            }));
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    activeGroup = n;
                    tapModKey(SDLK_LCTRL, key);      /* assign the selection */
                    styleGroups();
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(40));
            if (i > 1) lp.leftMargin = dp(3);
            row.addView(b, lp);
            groupButtons.add(b);
        }
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.topMargin = dp(4);
        col.addView(row, rl);

        /* Centred between the formation bar (ends at 336) and the grid (starts
           at 915 - 280): the free span's midpoint, relative to screen centre. */
        FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, dp(8));
        lp.leftMargin = dp(28);
        hud.addView(col, lp);
        gameViews.add(col);
        styleGroups();
    }

    private void styleGroups() {
        for (int i = 0; i < groupButtons.size(); i++) {
            int n = i + 1;
            TextView b = groupButtons.get(i);
            boolean used = (groupMask & (1 << i)) != 0;
            if (n == activeGroup && used) {
                b.setBackground(panelBg(C_CYAN_SOFT, C_CYAN, 6));
                b.setTextColor(C_INK);
            } else if (used) {
                b.setBackground(panelBg(0x2E5FD3DE, C_CYAN, 6));
                b.setTextColor(C_BRIGHT);
            } else {
                b.setBackground(panelBg(0x66101C22, 0x55FFFFFF & C_FRAME, 6));
                b.setTextColor(C_DIM);
            }
        }
    }

    private FrameLayout gridCell(int res, String name, View.OnClickListener l) {
        FrameLayout c = cell(res, 0, 28, name, l);
        c.setBackground(panelBg(C_CELL, C_CELL_EDGE, 8));
        return c;
    }

    private void buildCommandGrid() {
        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(6);
        grid.setPadding(dp(2), dp(2), dp(2), dp(2));
        grid.setBackground(panelBg(C_PANEL, C_FRAME, 10));

        atkCell = gridCell(R.drawable.ic_v2_cmd_attack, "Attack: tap a target", new View.OnClickListener() {
            @Override public void onClick(View v) { setTapMode(tapMode == TAP_ATTACK ? TAP_NORMAL : TAP_ATTACK); }
        });
        grdCell = gridCell(R.drawable.ic_v2_cmd_guard, "Guard: tap a ship", new View.OnClickListener() {
            @Override public void onClick(View v) { setTapMode(tapMode == TAP_GUARD ? TAP_NORMAL : TAP_GUARD); }
        });
        View[] cells = {
            gridCell(R.drawable.ic_v2_cmd_harvest, "Harvest", cmdClick(CMD_HARVEST)),
            atkCell,
            gridCell(R.drawable.ic_v2_cmd_selectall, "Select all on screen", keyClick('e')),
            grdCell,
            gridCell(R.drawable.ic_v2_cmd_retire, "Retire", cmdClick(CMD_RETIRE)),
            gridCell(R.drawable.ic_v2_cmd_special, "Special operation", keyClick('z')),
            gridCell(R.drawable.ic_v2_cmd_launch, "Launch", cmdClick(CMD_LAUNCH)),
            gridCell(R.drawable.ic_v2_cmd_move, "Move", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { nativeMoveShips(); } catch (Throwable t) { Log.e("GoK", "move", t); }
                }
            }),
            gridCell(R.drawable.ic_v2_cmd_kamikaze, "Kamikaze", keyClick('k')),
            gridCell(R.drawable.ic_v2_cmd_dock, "Dock", cmdClick(CMD_DOCK)),
            gridCell(R.drawable.ic_v2_cmd_stop, "Stop: cancel orders", cmdClick(CMD_STOP)),
            gridCell(R.drawable.ic_v2_cmd_scuttle, "Scuttle (tap twice)", cmdClick(CMD_SCUTTLE)),
        };
        for (int i = 0; i < cells.length; i++) {
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.width = dp(42);
            lp.height = dp(44);
            lp.leftMargin = (i % 6) > 0 ? dp(2) : 0;
            lp.topMargin = i >= 6 ? dp(2) : 0;
            grid.addView(cells[i], lp);
        }
        hud.addView(grid, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.RIGHT, dp(12), dp(10)));
        gameViews.add(grid);
        styleToggles();
    }

    private void styleToggles() {
        if (atkCell == null) return;
        atkCell.setBackground(tapMode == TAP_ATTACK
            ? panelBg(0x40E5533D, C_RED, 8) : panelBg(C_CELL, C_CELL_EDGE, 8));
        grdCell.setBackground(tapMode == TAP_GUARD
            ? panelBg(0x403C9EE8, 0xFF5FB0F0, 8) : panelBg(C_CELL, C_CELL_EDGE, 8));
    }

    private void buildHint() {
        TextView t = label(cursorOnly ? HINT_CURSOR : HINT_DIRECT, 12, C_TEXT, false);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackground(panelBg(0xE6061016, C_FRAME, 8));
        hintPill = t;
        hud.addView(t, at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(56)));
        t.setVisibility(View.GONE);
    }

    /** Mission subtitles / fleet-command speech, drawn natively below the top
        HUD row (the engine's letterbox bar is suppressed outside cinematics). */
    private void buildSubtitle() {
        TextView t = label("", 14, C_BRIGHT, false);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(4);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        t.setBackground(panelBg(0xD9061016, C_FRAME, 8));
        t.setShadowLayer(dp(2), 0, dp(1), 0xFF000000);
        FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(64));
        t.setMaxWidth(dp(560));
        subtitleView = t;
        /* outside the HUD: tutorial instructions also show over the sensors manager */
        android.widget.RelativeLayout.LayoutParams rl = new android.widget.RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL);
        rl.topMargin = dp(64);
        mLayout.addView(t, rl);
        t.setVisibility(View.GONE);
    }

    private static final String HINT_DIRECT =
        "Tap: select  \u00B7  Drag: box select  \u00B7  Hold: orders  \u00B7  2 fingers: orbit / zoom  \u00B7  3 fingers: pan";
    private static final String HINT_CURSOR =
        "Cursor mode: drag moves the cursor  \u00B7  click buttons above the grid  \u00B7  2 fingers: orbit / zoom";

    private final Runnable hideHint = new Runnable() {
        @Override public void run() { if (hintPill != null) hintPill.setVisibility(View.GONE); }
    };

    private void showHint() {
        hintPill.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideHint);
        ui.postDelayed(hideHint, 8000);
    }

    private void buildMoveMode() {
        /* Banner */
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(14), 0, dp(14), 0);
        banner.setBackground(panelBg(0xDB061016, C_FRAME, 10));
        ImageView mi = new ImageView(this);
        mi.setImageResource(R.drawable.ic_v2_cmd_move);
        banner.addView(mi, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView title = label("MOVE", 15, C_BRIGHT, true);
        title.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.leftMargin = dp(10);
        banner.addView(title, tl);
        TextView sub = label("Drag on the disc to aim  \u00B7  slider sets altitude", 14, C_MUTED, false);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.leftMargin = dp(12);
        banner.addView(sub, sl);
        moveBanner = banner;
        hud.addView(banner, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44),
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(12)));

        /* Altitude slider on the right edge */
        LinearLayout alt = new LinearLayout(this);
        alt.setOrientation(LinearLayout.VERTICAL);
        alt.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView al = label("ALT", 12, C_MUTED, true);
        al.setLetterSpacing(0.12f);
        alt.addView(al);
        altitudeSlider = new AltitudeSlider(this);
        altitudeSlider.setContentDescription("Altitude");
        LinearLayout.LayoutParams asl = new LinearLayout.LayoutParams(dp(56), 0, 1f);
        asl.topMargin = dp(6);
        alt.addView(altitudeSlider, asl);
        altitudePanel = alt;
        FrameLayout.LayoutParams apl = new FrameLayout.LayoutParams(dp(56),
            ViewGroup.LayoutParams.MATCH_PARENT, Gravity.RIGHT);
        apl.rightMargin = dp(16);
        apl.topMargin = dp(70);
        apl.bottomMargin = dp(76);
        hud.addView(alt, apl);

        /* Cancel (bottom-left) */
        LinearLayout cancel = new LinearLayout(this);
        cancel.setOrientation(LinearLayout.HORIZONTAL);
        cancel.setGravity(Gravity.CENTER_VERTICAL);
        cancel.setPadding(dp(18), 0, dp(18), 0);
        cancel.setBackground(panelBg(0xDB061016, C_FRAME, 10));
        ImageView ci = new ImageView(this);
        ci.setImageResource(R.drawable.ic_v2_cancel);
        cancel.addView(ci, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView cl = label("CANCEL", 15, C_TEXT, true);
        cl.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams cll = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cll.leftMargin = dp(8);
        cancel.addView(cl, cll);
        cancel.setClickable(true);
        cancel.setContentDescription("Cancel move");
        cancel.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { nativeMoveCancel(); } catch (Throwable t) { Log.e("GoK", "cancel", t); }
            }
        }));
        moveCancel = cancel;
        hud.addView(cancel, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52),
            Gravity.BOTTOM | Gravity.LEFT, dp(12), dp(10)));

        /* Confirm (bottom-right) */
        LinearLayout confirm = new LinearLayout(this);
        confirm.setOrientation(LinearLayout.HORIZONTAL);
        confirm.setGravity(Gravity.CENTER_VERTICAL);
        confirm.setPadding(dp(22), 0, dp(22), 0);
        confirm.setBackground(panelBg(C_GREEN, C_GREEN, 10));
        ImageView ok = new ImageView(this);
        ok.setImageResource(R.drawable.ic_hud_check);
        ok.setImageTintList(ColorStateList.valueOf(C_GREEN_INK));
        confirm.addView(ok, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView okl = label("CONFIRM", 15, C_GREEN_INK, true);
        okl.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams okp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okp.leftMargin = dp(8);
        confirm.addView(okl, okp);
        confirm.setClickable(true);
        confirm.setContentDescription("Confirm move");
        confirm.setOnClickListener(withHaptics(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { nativeMoveConfirm(); } catch (Throwable t) { Log.e("GoK", "confirm", t); }
            }
        }));
        moveConfirm = confirm;
        hud.addView(confirm, at(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52),
            Gravity.BOTTOM | Gravity.RIGHT, dp(12), dp(10)));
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

        /* inMenu|paused|moveMode|numSelected|healthPct|RU|groupMask|tactics|formation|cinema|subtitle|summary */
        String[] f = s.split("\\|", 12);
        if (f.length < 9) return;
        boolean wasMenu = inMenu, wasMove = moveMode;
        inMenu   = !"0".equals(f[0]);
        paused   = "1".equals(f[1]);
        moveMode = "1".equals(f[2]);
        int numSel = parse(f[3]);
        int health = parse(f[4]);
        int ru     = parse(f[5]);
        int groups = parse(f[6]);
        int tac    = parse(f[7]);
        int form   = parse(f[8]);
        cinema = f.length > 9 && "1".equals(f[9]);
        String sub = f.length > 10 ? f[10].trim() : "";
        String summary = f.length > 11 ? f[11] : "";
        if (!sub.contentEquals(subtitleView.getText())) subtitleView.setText(sub);
        subtitleView.setTag(sub.isEmpty() ? null : Boolean.TRUE);

        if (inMenu && !wasMenu) releaseHeldKeys();
        if (moveMode && !wasMove) { altitudeSlider.reset(); revealHud(); }
        if (!inMenu && wasMenu) revealHud();
        if (!inMenu && wasMenu && !hintShown) {
            hintShown = true;
            showHint();
        }

        setChips(summary);
        ViewGroup.LayoutParams hl = healthFill.getLayoutParams();
        int barW = Math.max(0, chips.getWidth());
        hl.width = barW * Math.max(0, Math.min(100, health)) / 100;
        healthFill.setLayoutParams(hl);
        int hc = health < 35 ? C_RED : C_GREEN;
        healthFill.setBackground(panelBg(hc, 0, 2));
        ruText.setText(String.format(java.util.Locale.US, "%d", ru));
        pauseIcon.setImageResource(paused ? R.drawable.ic_hud_play : R.drawable.ic_hud_pause);
        ((View) pauseIcon.getParent()).setContentDescription(paused ? "Resume" : "Pause");
        if (groups != groupMask) {
            groupMask = groups;
            styleGroups();
        }
        if (numSel > 0) {
            if (tac != tactics) { tactics = tac; styleTactics(); }
            if (form != formation) { formation = form; styleFormations(); }
        } else {
            if (tactics != -1) { tactics = -1; styleTactics(); }
            if (formation != -1) { formation = -1; styleFormations(); }
        }
        chipRow.setTag(numSel > 0 ? Boolean.TRUE : Boolean.FALSE);
        applyVisibility();
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    /* ------------------------------------------------------------------ */
    /*  Auto-hide                                                          */
    /* ------------------------------------------------------------------ */

    private final Runnable hideHudRunnable = new Runnable() {
        @Override public void run() {
            if (hud == null || !hudAutoHide || inMenu || moveMode || lmbHeld
                || hintPill.getVisibility() == View.VISIBLE) {
                scheduleHudHide();
                return;
            }
            hudHidden = true;
            hud.animate().cancel();
            hud.animate().alpha(0f).setDuration(400).withEndAction(new Runnable() {
                @Override public void run() {
                    /* invisible views take no touches: they reach the game */
                    if (hudHidden) hud.setVisibility(View.INVISIBLE);
                }
            }).start();
        }
    };

    private void scheduleHudHide() {
        ui.removeCallbacks(hideHudRunnable);
        if (hudAutoHide) ui.postDelayed(hideHudRunnable, HUD_IDLE_MS);
    }

    private void revealHud() {
        if (hud != null && hudHidden) {
            hudHidden = false;
            hud.animate().cancel();
            applyVisibility();
            hud.animate().alpha(1f).setDuration(150).start();
        } else if (hud != null && !hudHidden && hud.getAlpha() < 1f) {
            hud.animate().cancel();
            hud.setAlpha(1f);
        }
        scheduleHudHide();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
            || ev.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            revealHud();
        }
        return super.dispatchTouchEvent(ev);
    }

    private void applyVisibility() {
        if (hud == null) return;
        subtitleView.setVisibility(subtitleView.getTag() != null && !cinema ? View.VISIBLE : View.GONE);
        if (subtitleView.getVisibility() == View.VISIBLE && mLayout.getChildAt(mLayout.getChildCount() - 1) != subtitleView) subtitleView.bringToFront();
        if (inMenu || cinema) {
            hud.setVisibility(View.GONE);
            return;
        }
        hud.setVisibility(hudHidden ? View.INVISIBLE : View.VISIBLE);
        int game = moveMode ? View.GONE : View.VISIBLE;
        int move = moveMode ? View.VISIBLE : View.GONE;
        for (View v : gameViews) v.setVisibility(game);
        clickPad.setVisibility(!moveMode && cursorOnly ? View.VISIBLE : View.GONE);
        styleCursorToggle();
        if (!moveMode && !Boolean.TRUE.equals(chipRow.getTag())) chipRow.setVisibility(View.INVISIBLE);
        if (moveMode) hintPill.setVisibility(View.GONE);
        moveBanner.setVisibility(move);
        altitudePanel.setVisibility(move);
        moveCancel.setVisibility(move);
        moveConfirm.setVisibility(move);
    }

    /* ------------------------------------------------------------------ */
    /*  Camera disc (decorative target; tap focuses the selection)         */
    /* ------------------------------------------------------------------ */

    private final class CameraDisc extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        private android.graphics.DashPathEffect dash;

        CameraDisc(Context c) {
            super(c);
            dash = new android.graphics.DashPathEffect(new float[] { dp(10), dp(5) }, 0);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(0x995FD3DE);
            paint.setPathEffect(dash);
            r.set(cx - w * 0.47f, cy - h * 0.43f, cx + w * 0.47f, cy + h * 0.43f);
            canvas.drawOval(r, paint);
            paint.setPathEffect(null);
            paint.setStrokeWidth(Math.max(1, dp(1)));
            paint.setColor(0x595FD3DE);
            r.set(cx - w * 0.36f, cy - h * 0.32f, cx + w * 0.36f, cy + h * 0.32f);
            canvas.drawOval(r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x8CB9C6CB);
            r.set(cx - w * 0.22f, cy - h * 0.2f, cx + w * 0.22f, cy + h * 0.2f);
            canvas.drawOval(r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x99E6F2F4);
            canvas.drawLine(cx - w * 0.15f, cy, cx + w * 0.15f, cy, paint);
            canvas.drawLine(cx, cy - h * 0.17f, cx, cy + h * 0.17f, paint);
        }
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
            setBackground(panelBg(0xDB061016, C_FRAME, 10));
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
            paint.setColor(C_FRAME);
            canvas.drawLine(cx, top, cx, bottom, paint);
            paint.setColor(C_CYAN);
            canvas.drawLine(cx, mid, cx, y, paint);
            paint.setStrokeWidth(dp(2));
            paint.setColor(C_MUTED);
            canvas.drawLine(cx - dp(8), mid, cx + dp(8), mid, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(C_INK);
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
