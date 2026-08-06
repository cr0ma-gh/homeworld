package org.homeworld.gok;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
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
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

/**
 * Homeworld Android front-end. Subclasses SDLActivity to load our native
 * libraries and to lay an on-screen control surface over the game: a compact
 * always-on quick bar (pointer buttons + the orders you issue constantly) and
 * a slide-out command panel holding the rest of Homeworld's fleet commands,
 * so the whole keyboard command set is reachable on a touch device.
 *
 * Everything the overlay does is expressed as SDL events pushed into the
 * engine (see the JNI entry points in src/SDL/main.c), so the engine treats a
 * button exactly like the physical key or mouse button it stands for.
 */
public class HomeworldActivity extends SDLActivity {

    /* --- SDL scancodes (SDL_scancode.h; the USB HID usage numbers). The
       engine's command table is written directly in terms of scancodes
       (src/Game/Key.h + src/Game/KeyBindings.c), so the overlay speaks
       scancodes too -- no keycode/layout translation in between. */
    private static final int SC_B = 5,  SC_C = 6,  SC_D = 7,  SC_E = 8;
    private static final int SC_F = 9,  SC_H = 11, SC_K = 14, SC_L = 15;
    private static final int SC_M = 16, SC_R = 21, SC_S = 22, SC_V = 25;
    private static final int SC_Z = 29;
    private static final int SC_1 = 30;                 /* 1..5 are SC_1 + n */
    private static final int SC_ESCAPE       = 41;
    private static final int SC_TAB          = 43;
    private static final int SC_SPACE        = 44;
    private static final int SC_LEFTBRACKET  = 47;
    private static final int SC_RIGHTBRACKET = 48;
    private static final int SC_GRAVE        = 53;
    private static final int SC_CAPSLOCK     = 57;
    private static final int SC_HOME         = 74;
    private static final int SC_LCTRL        = 224;
    private static final int SC_LSHIFT       = 225;

    private static final int SDL_BUTTON_LEFT  = 1;
    private static final int SDL_BUTTON_RIGHT = 3;

    /* Accent colours: one per command family, so a button's job is readable at
       a glance without reading the label. */
    private static final int COL_INPUT   = Color.rgb(255, 200,  80);  /* pointer / modifier */
    private static final int COL_ORDER   = Color.rgb(120, 220, 120);  /* orders to the fleet */
    private static final int COL_MANAGE  = Color.rgb(130, 195, 255);  /* managers / views    */
    private static final int COL_GROUP   = Color.rgb(200, 155, 255);  /* hot-key groups      */
    private static final int COL_DANGER  = Color.rgb(255, 120, 105);  /* irreversible        */

    private static final String PREFS         = "gok_overlay";
    private static final String PREF_BAR_OPEN = "bar_open";

    public native void nativeInjectSDLScancode(int scancode, boolean down);
    public native void nativeInjectSDLMouseButton(int sdlBtn, boolean down);
    public native void nativeMoveShips();      /* Move = Homeworld movement disk  */
    public native void nativeForceAttack();    /* Atk  = Ctrl+Shift+LMB at cursor */
    public native void nativeSetAtkMode(boolean on);  /* drag-band turns into a band-attack */
    /* Modifier+key as one command (Ctrl+digit = assign group, Shift+` = select none):
       the modifier is held for a few frames so the engine still sees it when it
       dispatches the key. */
    public native void nativeInjectModifiedKey(int modScancode, int scancode);
    public native void nativeOrderWheelClosed();      /* the order wheel is off screen again */
    public native boolean nativeIsInMenu();    /* true in front-end/menus, false in live gameplay */

    /* "Attack mode" toggle: when ON, the LMB overlay button issues
       Ctrl+Shift+LMB (force-attack) instead of a normal LMB click, and a drag
       on the game surface band-attacks. Lets the player rain attack orders on
       multiple targets without reaching for the toggle between each one. */
    private boolean atkMode = false;
    private Button  atkBtn  = null;

    /* Sticky Shift. On a keyboard Shift is held while clicking; with one
       thumb on a phone that is impossible, so the button latches instead:
       tap to arm, tap again (or leave gameplay) to release. */
    private boolean shiftLatched = false;
    private Button  shiftBtn     = null;

    private LinearLayout overlayContainer  = null;  /* whole [chevron][stack]; hidden in menus */
    private LinearLayout overlayStack      = null;  /* command panel + quick bar               */
    private LinearLayout commandPanel      = null;  /* slide-out extra commands                */
    private Button       overlayToggleBtn  = null;
    private Button       panelToggleBtn    = null;
    private boolean      barVisible        = true;
    private boolean      panelVisible      = false;
    private Handler      overlayPoll       = null;  /* polls nativeIsInMenu() to show/hide */
    private RelativeLayout orderWheel      = null;  /* press-and-hold order ring, null when down */

    /* LAN multiplayer: Android drops inbound UDP broadcast/multicast frames
       unless a MulticastLock is held, which would make Homeworld's broadcast-
       based LAN game discovery (NetworkInterface.c) never see any hosts. Held
       for the whole activity lifetime -- cheap enough for a game and avoids
       races with the engine's network threads starting on their own schedule. */
    private WifiManager.MulticastLock multicastLock = null;

    @Override
    protected String[] getLibraries() {
        return new String[] {
            "SDL2",
            "main"
        };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        /* The game data is installed by LauncherActivity (which runs first and
           copies it into getExternalFilesDir, where the engine reads it), so by
           the time we get here the data is already in place. */
        super.onCreate(savedInstanceState);

        /* Draw edge-to-edge across the full physical display, including under
           the camera cutout / hole-punch and the gesture/3-button navigation
           area (the latter shows up as a black bar on the right in landscape
           on a Pixel 9). SDL's own immersive flags only apply when the engine
           toggles fullscreen via SDL_SetWindowFullscreen, which we never call,
           so we apply the SYSTEM_UI_FLAG_* set ourselves. */
        Window w = getWindow();
        if (w != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                /* Android 11+: LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS = 3.
                   ALWAYS lets the window extend into the cutout area on EVERY
                   edge -- which we need because in landscape the camera hole-
                   punch sits on a "long edge" of the landscape view (so
                   SHORT_EDGES would leave a black bar there). */
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = 3;
                w.setAttributes(lp);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                /* Android 9-10: only SHORT_EDGES exists -- best-effort. */
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            w.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                /* Android 11+: tell the window not to fit decor (status/nav
                   bars and cutout) into the content area. Combined with the
                   immersive flags below this lets our surface span the full
                   physical display. */
                w.setDecorFitsSystemWindows(false);
            }
            applyImmersiveFlags();
        }

        if (mLayout != null) {
            /* SDLActivity adds mSurface with default WRAP_CONTENT params; in
               immersive + cutout-always mode we want the SurfaceView itself to
               fill the whole RelativeLayout (which now spans the full physical
               display). MATCH_PARENT guarantees no black gap on any side. */
            if (mSurface != null) {
                ViewGroup.LayoutParams slp = mSurface.getLayoutParams();
                if (slp != null) {
                    slp.width  = ViewGroup.LayoutParams.MATCH_PARENT;
                    slp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    mSurface.setLayoutParams(slp);
                }
            }
            addControlOverlay();
            startOverlayMenuPoll();
        }

        acquireMulticastLock();
    }

    /* ---------------------------------------------------------------- units */

    /** Density-independent pixels -> device pixels. Every size in the overlay
     *  goes through here: raw pixel sizes look right on exactly one phone and
     *  wrong (tiny or gigantic) on every other screen density. */
    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Width the display cutout eats on the left edge, so the overlay never
     *  ends up underneath a hole-punch camera in landscape. */
    private int cutoutInsetLeft() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return 0;
        try {
            android.view.WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
            if (insets == null) return 0;
            android.view.DisplayCutout cut = insets.getDisplayCutout();
            return cut == null ? 0 : cut.getSafeInsetLeft();
        } catch (Throwable t) {
            return 0;
        }
    }

    /* ------------------------------------------------------- overlay layout */

    private void addControlOverlay() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        barVisible = prefs.getBoolean(PREF_BAR_OPEN, true);

        /* The slide-out panel sits ABOVE the quick bar (the bar is pinned to
           the bottom edge), so opening it grows the overlay upwards and the
           bar buttons never move under the player's thumb. */
        commandPanel = buildCommandPanel();
        commandPanel.setVisibility(View.GONE);

        LinearLayout row1 = newRow();
        addLmbButton(row1);
        addKeyButton(row1, "RMB", SDL_BUTTON_RIGHT, COL_INPUT, true);
        addShiftButton(row1);
        addKeyButton(row1, "Esc", SC_ESCAPE, COL_INPUT, false);
        addKeyButton(row1, "Sensors", SC_SPACE, COL_MANAGE, false);

        LinearLayout row2 = newRow();
        addActionButton(row2, "Move", COL_ORDER, new Runnable() {
            @Override public void run() { nativeMoveShips(); }
        });
        addAtkButton(row2);
        addKeyButton(row2, "Focus", SC_F, COL_MANAGE, false);
        addKeyButton(row2, "Build", SC_B, COL_MANAGE, false);
        addPanelToggleButton(row2);

        overlayStack = new LinearLayout(this);
        overlayStack.setOrientation(LinearLayout.VERTICAL);
        overlayStack.addView(commandPanel, rowParams(0));
        overlayStack.addView(row1, rowParams(dp(6)));
        overlayStack.addView(row2, rowParams(dp(6)));
        overlayStack.setVisibility(barVisible ? View.VISIBLE : View.GONE);

        /* Wrap [toggle][stack] in a horizontal container so the chevron stays
           in the same screen position whether the stack is shown or hidden. */
        overlayContainer = new LinearLayout(this);
        overlayContainer.setOrientation(LinearLayout.HORIZONTAL);
        overlayContainer.setGravity(Gravity.BOTTOM);

        overlayToggleBtn = newButton(barVisible ? "‹" : "›", COL_INPUT, 20, dp(12), dp(7));
        overlayToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                barVisible = !barVisible;
                overlayStack.setVisibility(barVisible ? View.VISIBLE : View.GONE);
                overlayToggleBtn.setText(barVisible ? "‹" : "›");
                tick(v);
                getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_BAR_OPEN, barVisible).apply();
            }
        });

        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleLp.rightMargin = dp(8);
        toggleLp.gravity     = Gravity.BOTTOM;
        overlayContainer.addView(overlayToggleBtn, toggleLp);
        overlayContainer.addView(overlayStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        /* SDLActivity.mLayout is a RelativeLayout, so use its own LayoutParams + rules. */
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.addRule(RelativeLayout.ALIGN_PARENT_START);
        lp.leftMargin   = dp(88) + cutoutInsetLeft();
        lp.bottomMargin = dp(12);
        mLayout.addView(overlayContainer, lp);
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout.LayoutParams rowParams(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    /** The slide-out panel: everything that isn't frequent enough to earn a
     *  permanent slot on the quick bar, grouped into labelled rows. Each row
     *  scrolls horizontally so a narrow screen clips nothing. */
    private LinearLayout buildCommandPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(10));
        bg.setColor(Color.argb(170, 0, 0, 0));
        bg.setStroke(dp(1), Color.argb(120, 200, 200, 200));
        panel.setBackground(bg);
        panel.setPadding(dp(8), dp(6), dp(8), dp(6));

        /* Orders: what the selected ships should do. */
        LinearLayout orders = newPanelRow(panel, "ORDERS");
        addPanelKey(orders, "Dock",    SC_D,     COL_ORDER);
        addPanelKey(orders, "Harvest", SC_H,     COL_ORDER);
        addPanelKey(orders, "Special", SC_Z,     COL_ORDER);
        /* Bare ` undoes the last order given (kbCANCEL_ORDERS). */
        addPanelKey(orders, "Cancel",  SC_GRAVE, COL_ORDER);
        addPanelDanger(orders, "Kamikaze", SC_K, "Kamikaze");
        addPanelDanger(orders, "Scuttle",  SC_S, "Scuttle");

        /* Fleet: managers and the formation/tactics cyclers. */
        LinearLayout fleet = newPanelRow(panel, "FLEET");
        addPanelKey(fleet, "Research",  SC_R,             COL_MANAGE);
        addPanelKey(fleet, "Launch",    SC_L,             COL_MANAGE);
        addPanelKey(fleet, "Formation", SC_TAB,           COL_MANAGE, true);
        addPanelKey(fleet, "Tactic ‹",  SC_LEFTBRACKET,   COL_MANAGE, true);
        addPanelKey(fleet, "Tactic ›",  SC_RIGHTBRACKET,  COL_MANAGE, true);
        addPanelKey(fleet, "Overlay",   SC_CAPSLOCK,      COL_MANAGE, true);

        /* Selection: jump the selection around without hunting for ships. */
        LinearLayout select = newPanelRow(panel, "SELECT");
        addPanelKey(select, "Mothership", SC_HOME, COL_MANAGE);
        addPanelKey(select, "All visible", SC_E,   COL_MANAGE);
        addPanelKey(select, "Prev",        SC_C,   COL_MANAGE, true);
        addPanelKey(select, "Next",        SC_V,   COL_MANAGE, true);
        /* Shift+` = select none. With Shift already latched the modifier is
           down, so sending it again (and scheduling its release) would fight
           the latch -- send the bare key in that case. */
        addPanelAction(select, "Deselect", COL_MANAGE, new Runnable() {
            @Override public void run() {
                if (shiftLatched) {
                    nativeInjectSDLScancode(SC_GRAVE, true);
                    nativeInjectSDLScancode(SC_GRAVE, false);
                } else {
                    nativeInjectModifiedKey(SC_LSHIFT, SC_GRAVE);
                }
            }
        }, false);
        addPanelAction(select, "Help", COL_INPUT, new Runnable() {
            @Override public void run() { showHelpDialog(); }
        }, true);

        /* Hot-key groups: tap recalls, long-press assigns the selection. */
        LinearLayout groups = newPanelRow(panel, "GROUPS");
        for (int n = 1; n <= 5; n++) {
            addPanelGroup(groups, n);
        }
        TextView hint = new TextView(this);
        hint.setText("tap = select · hold = assign");
        hint.setTextColor(Color.argb(190, 190, 190, 190));
        hint.setTextSize(11);
        hint.setPadding(dp(6), 0, dp(6), 0);
        groups.addView(hint);

        return panel;
    }

    /** A labelled, horizontally scrollable row inside the command panel. */
    private LinearLayout newPanelRow(LinearLayout panel, String label) {
        LinearLayout line = newRow();

        TextView tag = new TextView(this);
        tag.setText(label);
        tag.setTextColor(Color.argb(190, 170, 170, 170));
        tag.setTextSize(10);
        tag.setTypeface(tag.getTypeface(), Typeface.BOLD);
        tag.setWidth(dp(58));
        line.addView(tag);

        LinearLayout buttons = newRow();
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(buttons, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        panel.addView(line, rowParams(panel.getChildCount() == 0 ? 0 : dp(4)));
        return buttons;
    }

    /* -------------------------------------------------------------- buttons */

    /** Shared button look: dark translucent pill with a family-coloured edge. */
    private Button newButton(String label, int accent, float sizeSp, int padH, int padV) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(sizeSp);
        b.setTypeface(b.getTypeface(), Typeface.BOLD);
        b.setAllCaps(false);
        b.setPadding(padH, padV, padH, padV);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setHapticFeedbackEnabled(true);
        b.setBackground(pill(accent, false));
        b.setAlpha(0.85f);
        return b;
    }

    private GradientDrawable pill(int accent, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(8));
        bg.setColor(active
                ? Color.argb(190, Color.red(accent) / 3, Color.green(accent) / 3, Color.blue(accent) / 3)
                : Color.argb(110, 0, 0, 0));
        bg.setStroke(dp(1), active ? accent : Color.argb(185, Color.red(accent),
                                                          Color.green(accent), Color.blue(accent)));
        return bg;
    }

    /** Quick-bar sized button. */
    private Button newBarButton(String label, int accent) {
        return newButton(label, accent, 15, dp(13), dp(8));
    }

    /** Command-panel sized button (denser: more commands, less real estate). */
    private Button newPanelButton(String label, int accent) {
        return newButton(label, accent, 13, dp(10), dp(6));
    }

    private void addToRow(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        row.addView(b, lp);
    }

    /** Short vibration so a press registers even when the button is under a
     *  thumb the player can't see past. Respects the system haptics setting. */
    private void tick(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** Press-and-hold button: the key (or mouse button) is down for exactly as
     *  long as the finger is, which is what modifier-style and repeatable
     *  commands need. */
    private void bindHold(final Button b, final int code, final boolean isMouse, final int accent) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    if (isMouse) nativeInjectSDLMouseButton(code, true);
                    else         nativeInjectSDLScancode(code, true);
                    v.setBackground(pill(accent, true));
                    v.setAlpha(1.0f);
                    tick(v);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (isMouse) nativeInjectSDLMouseButton(code, false);
                    else         nativeInjectSDLScancode(code, false);
                    v.setBackground(pill(accent, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
    }

    /** Tap button: runs an action on press. `keepPanel` marks the commands you
     *  normally fire several times in a row (cyclers, groups, Help), which do
     *  not auto-close the command panel. */
    private void bindTap(final Button b, final int accent, final Runnable action,
                         final boolean keepPanel) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    action.run();
                    v.setBackground(pill(accent, true));
                    v.setAlpha(1.0f);
                    tick(v);
                    if (!keepPanel) closePanel();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.setBackground(pill(accent, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
    }

    private void addKeyButton(LinearLayout row, String label, int code, int accent, boolean isMouse) {
        Button b = newBarButton(label, accent);
        bindHold(b, code, isMouse, accent);
        addToRow(row, b);
    }

    private void addActionButton(LinearLayout row, String label, int accent, Runnable action) {
        Button b = newBarButton(label, accent);
        bindTap(b, accent, action, true);
        addToRow(row, b);
    }

    private void addPanelKey(LinearLayout row, String label, int scancode, int accent) {
        addPanelKey(row, label, scancode, accent, false);
    }

    /** `keepPanel` is for the commands you tap repeatedly -- cycling formation,
     *  tactics or the selection -- which would be miserable if every press
     *  folded the panel away. Everything else is a one-shot order, so the panel
     *  closes and hands the screen back to the battle. */
    private void addPanelKey(LinearLayout row, String label, final int scancode,
                             int accent, boolean keepPanel) {
        Button b = newPanelButton(label, accent);
        bindTap(b, accent, new Runnable() {
            @Override public void run() {
                nativeInjectSDLScancode(scancode, true);
                nativeInjectSDLScancode(scancode, false);
            }
        }, keepPanel);
        addToRow(row, b);
    }

    private void addPanelAction(LinearLayout row, String label, int accent,
                                Runnable action, boolean keepPanel) {
        Button b = newPanelButton(label, accent);
        bindTap(b, accent, action, keepPanel);
        addToRow(row, b);
    }

    /** Irreversible orders (Scuttle, Kamikaze) need a deliberate long-press:
     *  a stray tap on a crowded overlay must not cost you a fleet. */
    private void addPanelDanger(LinearLayout row, final String label,
                                final int scancode, final String what) {
        final Button b = newPanelButton(label, COL_DANGER);
        b.setOnTouchListener(new View.OnTouchListener() {
            private final Handler h = new Handler(getMainLooper());
            private final Runnable fire = new Runnable() {
                @Override public void run() {
                    nativeInjectSDLScancode(scancode, true);
                    nativeInjectSDLScancode(scancode, false);
                    b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    toast(what + " ordered");
                    closePanel();
                }
            };
            private boolean fired = false;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    fired = false;
                    v.setBackground(pill(COL_DANGER, true));
                    v.setAlpha(1.0f);
                    tick(v);
                    h.postDelayed(new Runnable() {
                        @Override public void run() { fired = true; fire.run(); }
                    }, 600);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    h.removeCallbacksAndMessages(null);
                    v.setBackground(pill(COL_DANGER, false));
                    v.setAlpha(0.85f);
                    if (!fired && a == MotionEvent.ACTION_UP) {
                        toast("Hold to " + what.toLowerCase());
                    }
                }
                return true;
            }
        });
        addToRow(row, b);
    }

    /** Hot-key group N: tap recalls the group, long-press assigns the current
     *  selection to it -- the touch equivalent of digit / Ctrl+digit. */
    private void addPanelGroup(LinearLayout row, final int n) {
        final int scancode = SC_1 + (n - 1);
        final Button b = newPanelButton(String.valueOf(n), COL_GROUP);
        b.setOnTouchListener(new View.OnTouchListener() {
            private final Handler h = new Handler(getMainLooper());
            private boolean assigned = false;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    assigned = false;
                    v.setBackground(pill(COL_GROUP, true));
                    v.setAlpha(1.0f);
                    tick(v);
                    h.postDelayed(new Runnable() {
                        @Override public void run() {
                            assigned = true;
                            nativeInjectModifiedKey(SC_LCTRL, scancode);
                            b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            toast("Selection assigned to group " + n);
                        }
                    }, 500);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    h.removeCallbacksAndMessages(null);
                    v.setBackground(pill(COL_GROUP, false));
                    v.setAlpha(0.85f);
                    if (!assigned && a == MotionEvent.ACTION_UP) {
                        nativeInjectSDLScancode(scancode, true);
                        nativeInjectSDLScancode(scancode, false);
                    }
                }
                return true;
            }
        });
        addToRow(row, b);
    }

    /** LMB with conditional dispatch: a normal click, unless attack-mode is on,
     *  in which case it force-attacks (Ctrl+Shift+LMB) at the cursor. */
    private void addLmbButton(LinearLayout row) {
        Button b = newBarButton("LMB", COL_INPUT);
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    if (atkMode) nativeForceAttack();
                    else         nativeInjectSDLMouseButton(SDL_BUTTON_LEFT, true);
                    v.setBackground(pill(COL_INPUT, true));
                    v.setAlpha(1.0f);
                    tick(v);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (!atkMode) nativeInjectSDLMouseButton(SDL_BUTTON_LEFT, false);
                    v.setBackground(pill(COL_INPUT, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
        addToRow(row, b);
    }

    /** Shift as a latch rather than a hold (see shiftLatched). */
    private void addShiftButton(LinearLayout row) {
        shiftBtn = newBarButton("⇧", COL_INPUT);
        shiftBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    setShiftLatched(!shiftLatched);
                    tick(v);
                }
                return true;
            }
        });
        addToRow(row, shiftBtn);
    }

    private void setShiftLatched(boolean on) {
        if (shiftLatched == on) return;
        shiftLatched = on;
        nativeInjectSDLScancode(SC_LSHIFT, on);
        if (shiftBtn != null) {
            shiftBtn.setBackground(pill(COL_INPUT, on));
            shiftBtn.setAlpha(on ? 1.0f : 0.85f);
        }
    }

    /** Attack-mode latch: turns LMB (and a drag on the game surface) into a
     *  force-attack until pressed again. Glows red while armed. */
    private void addAtkButton(LinearLayout row) {
        atkBtn = newBarButton("Atk", COL_ORDER);
        atkBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    atkMode = !atkMode;
                    nativeSetAtkMode(atkMode);
                    atkBtn.setBackground(pill(atkMode ? COL_DANGER : COL_ORDER, atkMode));
                    atkBtn.setAlpha(atkMode ? 1.0f : 0.85f);
                    tick(v);
                }
                return true;
            }
        });
        addToRow(row, atkBtn);
    }

    /** "⋯" opens/closes the command panel. */
    private void addPanelToggleButton(LinearLayout row) {
        panelToggleBtn = newBarButton("⋯", COL_INPUT);
        panelToggleBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    setPanelVisible(!panelVisible);
                    tick(v);
                }
                return true;
            }
        });
        addToRow(row, panelToggleBtn);
    }

    private void setPanelVisible(boolean on) {
        panelVisible = on;
        if (commandPanel != null) {
            commandPanel.setVisibility(on ? View.VISIBLE : View.GONE);
        }
        if (panelToggleBtn != null) {
            panelToggleBtn.setBackground(pill(COL_INPUT, on));
            panelToggleBtn.setAlpha(on ? 1.0f : 0.85f);
        }
    }

    /** Close the panel after a one-shot command so it stops covering the view.
     *  Cyclers, groups and Help opt out of this (see bindTap's keepPanel). */
    private void closePanel() {
        if (panelVisible) setPanelVisible(false);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /* ----------------------------------------------------------- order wheel */

    /** Called from the engine (src/SDL/main.c) when a press-and-hold on the
     *  battle view asks for the order wheel. The engine has already snapped the
     *  cursor under the finger and passes that spot in surface pixels, so the
     *  ring opens where the thumb is and the orders land there too. Arrives on
     *  the game thread, so hop to the UI thread. */
    public void gokShowOrderWheel(final int x, final int y) {
        runOnUiThread(new Runnable() {
            @Override public void run() { openOrderWheel(x, y); }
        });
    }

    /** The wheel: the orders you give a selected fleet, laid out in a ring
     *  around the cursor so they are a thumb-flick away instead of a reach to
     *  the corner of the screen. A scrim behind it swallows everything else, so
     *  a stray tap can't order the fleet somewhere by accident. */
    private void openOrderWheel(int x, int y) {
        if (orderWheel != null) closeOrderWheel();

        final int btnW = dp(74);
        final int btnH = dp(40);
        final int radius = dp(86);

        orderWheel = new RelativeLayout(this);
        orderWheel.setBackgroundColor(Color.argb(90, 0, 0, 0));   /* dim the battle a little */
        orderWheel.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) closeOrderWheel();
                return true;                                       /* never falls through to the game */
            }
        });

        /* Ring order, clockwise from the top. Move and Attack -- the two you
           actually issue at a point in space -- sit at top and bottom where the
           thumb lands most easily. */
        final String[] labels    = { "Move", "Attack", "Dock", "Cancel", "Harvest", "Special" };
        final int[]    accents   = { COL_ORDER, COL_DANGER, COL_ORDER, COL_ORDER, COL_ORDER, COL_ORDER };
        final Runnable[] actions = new Runnable[] {
            new Runnable() { @Override public void run() { nativeMoveShips(); } },
            new Runnable() { @Override public void run() { nativeForceAttack(); } },
            keyAction(SC_D),
            keyAction(SC_GRAVE),
            keyAction(SC_H),
            keyAction(SC_Z),
        };

        int screenW = mLayout.getWidth();
        int screenH = mLayout.getHeight();
        for (int i = 0; i < labels.length; i++) {
            double angle = -Math.PI / 2.0 + (2.0 * Math.PI * i) / labels.length;
            int bx = x + (int) Math.round(radius * Math.cos(angle)) - btnW / 2;
            int by = y + (int) Math.round(radius * Math.sin(angle)) - btnH / 2;
            /* Keep the whole ring on screen when the cursor is near an edge. */
            if (screenW > 0) bx = Math.max(0, Math.min(bx, screenW - btnW));
            if (screenH > 0) by = Math.max(0, Math.min(by, screenH - btnH));

            Button b = newButton(labels[i], accents[i], 13, 0, 0);
            final Runnable action = actions[i];
            final int accent = accents[i];
            b.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent ev) {
                    int a = ev.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        v.setBackground(pill(accent, true));
                        tick(v);
                        action.run();
                        closeOrderWheel();
                    }
                    return true;
                }
            });

            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(btnW, btnH);
            lp.leftMargin = bx;
            lp.topMargin  = by;
            orderWheel.addView(b, lp);
        }

        mLayout.addView(orderWheel, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        orderWheel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private Runnable keyAction(final int scancode) {
        return new Runnable() {
            @Override public void run() {
                nativeInjectSDLScancode(scancode, true);
                nativeInjectSDLScancode(scancode, false);
            }
        };
    }

    private void closeOrderWheel() {
        if (orderWheel != null) {
            mLayout.removeView(orderWheel);
            orderWheel = null;
        }
        nativeOrderWheelClosed();
    }

    /** Gesture + command reference. Touch controls are invisible by nature, so
     *  there has to be somewhere to read what the screen responds to. */
    private void showHelpDialog() {
        String text =
            "GESTURES\n"
          + "  1 finger      move the cursor (trackpad); drag = band-select\n"
          + "  2 fingers     drag = orbit the camera, pinch = zoom\n"
          + "                switch between the two without lifting; a quick\n"
          + "                flick lets the view coast to a stop\n"
          + "  3 fingers     drag = pan across space\n"
          + "  triple-tap    focus the camera on the selection\n"
          + "  press + hold  order wheel at your thumb (needs a selection):\n"
          + "                Move, Attack, Dock, Cancel, Harvest, Special\n"
          + "                tap anywhere outside it to dismiss\n\n"
          + "QUICK BAR\n"
          + "  LMB / RMB     click at the cursor\n"
          + "  ⇧             latches Shift on (add to selection); tap again to release\n"
          + "  Esc           game menu\n"
          + "  Sensors       sensors manager\n"
          + "  Move          movement disk for the selection\n"
          + "  Atk           latches force-attack: LMB and drags attack\n"
          + "  Focus / Build focus on selection / build manager\n"
          + "  ⋯             open the command panel\n"
          + "  ‹ / ›         hide or show the whole bar\n\n"
          + "COMMAND PANEL\n"
          + "  Orders        dock, harvest, ship special, cancel last order\n"
          + "  Kamikaze / Scuttle  hold to confirm -- a tap won't fire them\n"
          + "  Fleet         research, launch, formation and tactics cycling\n"
          + "  Select        mothership, all visible, prev/next, deselect\n"
          + "  Groups        tap a number to recall, hold it to assign\n\n"
          + "The panel folds away by itself after a one-shot order, and stays\n"
          + "open for the commands you repeat (formation, tactics, groups).";

        TextView body = new TextView(this);
        body.setText(text);
        body.setTextColor(Color.WHITE);
        body.setTextSize(13);
        body.setTypeface(Typeface.MONOSPACE);
        body.setPadding(dp(18), dp(14), dp(18), dp(14));
        HorizontalScrollView wide = new HorizontalScrollView(this);
        wide.addView(body);

        AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle("Touch controls")
            .setView(wide)
            .setPositiveButton("Close", null)
            .create();
        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                applyImmersiveFlags();   /* the dialog brings the system bars back */
            }
        });
        dlg.show();
    }

    /* -------------------------------------------------------- menu tracking */

    /** Poll the engine a few times a second and hide the on-screen control
     *  overlay while in menus/front-end (where it isn't needed -- menus are
     *  tapped directly -- and would overlap the centred menu panel), showing it
     *  again during live gameplay. */
    private void startOverlayMenuPoll() {
        overlayPoll = new Handler(getMainLooper());
        final Runnable poll = new Runnable() {
            private boolean lastInMenu = true;   /* start hidden until in-game */
            @Override public void run() {
                if (overlayContainer != null) {
                    boolean inMenu;
                    try { inMenu = nativeIsInMenu(); }
                    catch (Throwable t) { inMenu = true; }
                    if (inMenu != lastInMenu) {
                        lastInMenu = inMenu;
                        overlayContainer.setVisibility(inMenu ? View.GONE : View.VISIBLE);
                        if (inMenu) {
                            /* Leaving gameplay with a latch still armed would
                               strand a modifier down inside the menus, and an
                               order wheel would be pointing at a battle that
                               isn't on screen any more. */
                            setShiftLatched(false);
                            closePanel();
                            closeOrderWheel();
                        }
                    }
                }
                if (overlayPoll != null) overlayPoll.postDelayed(this, 250);
            }
        };
        overlayContainer.setVisibility(View.GONE);   /* hidden at boot (main menu) */
        overlayPoll.postDelayed(poll, 500);
    }

    /** Grab a WifiManager MulticastLock so the kernel delivers inbound UDP
     *  broadcast/multicast packets to us (needed for LAN game discovery). Safe
     *  no-op if Wi-Fi is off; released in onDestroy. */
    private void acquireMulticastLock() {
        try {
            WifiManager wifi = (WifiManager)
                getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("gok-lan");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
                Log.i("GoK", "MulticastLock acquired for LAN discovery");
            }
        } catch (Exception e) {
            Log.e("GoK", "Failed to acquire MulticastLock", e);
        }
    }

    @Override
    protected void onPause() {
        /* Don't leave a latched modifier held, or a wheel open, across a task
           switch -- the engine's touch layer would still think it owns the glass. */
        setShiftLatched(false);
        closeOrderWheel();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (overlayPoll != null) {
            overlayPoll.removeCallbacksAndMessages(null);
            overlayPoll = null;
        }
        if (multicastLock != null && multicastLock.isHeld()) {
            multicastLock.release();
        }
        super.onDestroy();
    }

    /** Hide the status and navigation bars in IMMERSIVE_STICKY mode, with
     *  LAYOUT_HIDE_NAVIGATION / LAYOUT_FULLSCREEN so our surface is sized to
     *  cover their reserved areas. Call from onCreate and re-apply whenever
     *  focus comes back, because the system restores visibility on user input. */
    private void applyImmersiveFlags() {
        Window w = getWindow();
        if (w == null) return;
        View decor = w.getDecorView();
        int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
                  | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                  | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                  | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        decor.setSystemUiVisibility(flags);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            /* SDLActivity.onWindowFocusChanged already runs, but it only does
               anything when SDL is in fullscreen mode. We are not, so re-apply
               our own immersive flags here (and not in onResume -- the bars
               un-hide on user touch and we'd miss those). */
            applyImmersiveFlags();
        }
    }
}
