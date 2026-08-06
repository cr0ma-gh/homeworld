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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

/**
 * Homeworld Android front-end. Subclasses SDLActivity to load our native
 * libraries and to lay an on-screen control surface over the game, built for a
 * phone held in landscape: a round-target cluster under each thumb in the
 * bottom corners -- left decides what you look at, right decides what the fleet
 * does -- with everything rarer behind a drawer, so the whole keyboard command
 * set is reachable without a button ever crossing the middle of the screen.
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

    /* Phone layout: the controls live in the two bottom corners, where thumbs
       already rest in landscape, and the middle of the glass is left clear for
       the camera and the battle. Left corner = what you look at, right corner =
       what you do, drawer = everything else. */
    private LinearLayout leftCluster       = null;  /* view / selection, left thumb  */
    private LinearLayout rightCluster      = null;  /* act, right thumb              */
    private LinearLayout drawer            = null;  /* the rest of the commands      */
    private View         drawerScrim       = null;  /* tap-outside-to-close          */
    private Button       overlayToggleBtn  = null;
    private Button       drawerToggleBtn   = null;
    private boolean      barVisible        = true;
    private boolean      drawerOpen        = false;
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

    /** Insets the display cutout eats, so no control ends up under a hole-punch
     *  camera -- which in landscape sits on whichever edge the phone was
     *  rotated towards, i.e. exactly where a thumb cluster wants to be. */
    private int cutoutInset(boolean right) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return 0;
        try {
            android.view.WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
            if (insets == null) return 0;
            android.view.DisplayCutout cut = insets.getDisplayCutout();
            if (cut == null) return 0;
            return right ? cut.getSafeInsetRight() : cut.getSafeInsetLeft();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** A phone, as opposed to a tablet. Drives how much the drawer shows at
     *  once -- the thumb clusters themselves are sized for a phone either way,
     *  because a bigger screen doesn't grow anybody's thumbs. */
    private boolean isPhone() {
        return getResources().getConfiguration().smallestScreenWidthDp < 600;
    }

    /* ------------------------------------------------------- overlay layout */

    private void addControlOverlay() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        barVisible = prefs.getBoolean(PREF_BAR_OPEN, true);

        /* Landscape on a phone: both thumbs are parked in the bottom corners and
           the middle of the glass is the battle. So the controls go to the
           corners, split by what they are for -- left thumb decides what you are
           looking at, right thumb decides what the fleet does -- and everything
           rarer hides in a drawer behind one button. Round targets, because a
           thumb is round and lands by feel, not by aim. */

        /* Left: view and selection. */
        leftCluster = newRow();
        overlayToggleBtn = newRoundButton(barVisible ? "▾" : "▴", COL_INPUT, dp(40), 15);
        overlayToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setBarVisible(!barVisible); tick(v); }
        });
        addToCluster(leftCluster, overlayToggleBtn);
        addRoundKey(leftCluster, "Sens", SC_SPACE, COL_MANAGE, dp(50));
        addRoundKey(leftCluster, "Bld",  SC_B,     COL_MANAGE, dp(50));
        addRoundKey(leftCluster, "Focus", SC_F,    COL_MANAGE, dp(50));
        addShiftButton(leftCluster);

        /* Right: act. Ordered so the most-used sits nearest the corner, where
           the thumb already is. */
        rightCluster = newRow();
        drawerToggleBtn = newRoundButton("⋯", COL_INPUT, dp(46), 17);
        drawerToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setDrawerOpen(!drawerOpen); tick(v); }
        });
        addToCluster(rightCluster, drawerToggleBtn);
        addAtkButton(rightCluster);
        addRoundAction(rightCluster, "Move", COL_ORDER, dp(56), new Runnable() {
            @Override public void run() { nativeMoveShips(); }
        });
        addLmbButton(rightCluster);

        int bottom = dp(14);
        RelativeLayout.LayoutParams leftLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        leftLp.addRule(RelativeLayout.ALIGN_PARENT_START);
        leftLp.leftMargin   = dp(14) + cutoutInset(false);
        leftLp.bottomMargin = bottom;
        mLayout.addView(leftCluster, leftLp);

        RelativeLayout.LayoutParams rightLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rightLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        rightLp.addRule(RelativeLayout.ALIGN_PARENT_END);
        rightLp.rightMargin  = dp(14) + cutoutInset(true);
        rightLp.bottomMargin = bottom;
        mLayout.addView(rightCluster, rightLp);

        setBarVisible(barVisible);
    }

    private void setBarVisible(boolean on) {
        barVisible = on;
        int vis = on ? View.VISIBLE : View.GONE;
        /* The toggle itself stays put, so there is always something to tap to
           bring the controls back. */
        for (int i = 1; i < leftCluster.getChildCount(); i++) {
            leftCluster.getChildAt(i).setVisibility(vis);
        }
        for (int i = 1; i < rightCluster.getChildCount(); i++) {
            rightCluster.getChildAt(i).setVisibility(vis);
        }
        if (overlayToggleBtn != null) overlayToggleBtn.setText(on ? "▾" : "▴");
        if (!on) setDrawerOpen(false);
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_BAR_OPEN, on).apply();
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /* ---------------------------------------------------------------- drawer */

    /** Everything that hasn't earned a permanent thumb slot, in a card that
     *  rises from the "⋯" button. It is modal on purpose: a scrim behind it
     *  swallows stray taps and closes on one, the way a mobile sheet does, so
     *  the drawer can't be left half-open over a battle. */
    private void setDrawerOpen(boolean open) {
        if (open == drawerOpen && (drawer != null) == open) return;
        drawerOpen = open;

        if (!open) {
            if (drawer != null)      { mLayout.removeView(drawer);      drawer = null; }
            if (drawerScrim != null) { mLayout.removeView(drawerScrim); drawerScrim = null; }
            if (drawerToggleBtn != null) {
                drawerToggleBtn.setBackground(round(COL_INPUT, false));
                drawerToggleBtn.setAlpha(0.85f);
            }
            return;
        }

        drawerScrim = new View(this);
        drawerScrim.setBackgroundColor(Color.argb(80, 0, 0, 0));
        drawerScrim.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) setDrawerOpen(false);
                return true;
            }
        });
        mLayout.addView(drawerScrim, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawer = buildDrawer();
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.addRule(RelativeLayout.ALIGN_PARENT_END);
        lp.rightMargin  = dp(14) + cutoutInset(true);
        lp.bottomMargin = dp(76);            /* clears the right cluster below it */
        mLayout.addView(drawer, lp);

        if (drawerToggleBtn != null) {
            drawerToggleBtn.setBackground(round(COL_INPUT, true));
            drawerToggleBtn.setAlpha(1.0f);
        }
    }

    private LinearLayout buildDrawer() {
        final int cols = isPhone() ? 3 : 4;

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);

        /* Bottom-up priority: the drawer opens upwards from the thumb, so the
           rows you reach for most sit lowest, nearest to it. */
        LinearLayout select = drawerSection(inner, "SELECT", cols);
        drawerKey(select, "Mothership", SC_HOME, COL_MANAGE, false);
        drawerKey(select, "All visible", SC_E,   COL_MANAGE, false);
        drawerKey(select, "Prev",        SC_C,   COL_MANAGE, true);
        drawerKey(select, "Next",        SC_V,   COL_MANAGE, true);
        /* Shift+` = select none. With Shift already latched the modifier is
           down, so sending it again (and scheduling its release) would fight
           the latch -- send the bare key in that case. */
        drawerAction(select, "Deselect", COL_MANAGE, false, new Runnable() {
            @Override public void run() {
                if (shiftLatched) {
                    nativeInjectSDLScancode(SC_GRAVE, true);
                    nativeInjectSDLScancode(SC_GRAVE, false);
                } else {
                    nativeInjectModifiedKey(SC_LSHIFT, SC_GRAVE);
                }
            }
        });
        drawerAction(select, "Help", COL_INPUT, true, new Runnable() {
            @Override public void run() { showHelpDialog(); }
        });

        LinearLayout fleet = drawerSection(inner, "FLEET", cols);
        drawerKey(fleet, "Research",  SC_R,            COL_MANAGE, false);
        drawerKey(fleet, "Launch",    SC_L,            COL_MANAGE, false);
        drawerKey(fleet, "Formation", SC_TAB,          COL_MANAGE, true);
        drawerKey(fleet, "Tactic ‹",  SC_LEFTBRACKET,  COL_MANAGE, true);
        drawerKey(fleet, "Tactic ›",  SC_RIGHTBRACKET, COL_MANAGE, true);
        drawerKey(fleet, "Overlay",   SC_CAPSLOCK,     COL_MANAGE, true);
        drawerKeyMouse(fleet, "RMB", SDL_BUTTON_RIGHT, COL_INPUT);
        drawerKey(fleet, "Menu", SC_ESCAPE, COL_INPUT, false);

        LinearLayout groups = drawerSection(inner, "GROUPS · tap recalls, hold assigns", cols);
        for (int n = 1; n <= 5; n++) drawerGroup(groups, n);

        LinearLayout orders = drawerSection(inner, "ORDERS", cols);
        drawerKey(orders, "Dock",    SC_D,     COL_ORDER, false);
        drawerKey(orders, "Harvest", SC_H,     COL_ORDER, false);
        drawerKey(orders, "Special", SC_Z,     COL_ORDER, false);
        /* Bare ` undoes the last order given (kbCANCEL_ORDERS). */
        drawerKey(orders, "Cancel",  SC_GRAVE, COL_ORDER, false);
        drawerDanger(orders, "Kamikaze", SC_K, "Kamikaze");
        drawerDanger(orders, "Scuttle",  SC_S, "Scuttle");

        /* Cap the height so the card can never swallow the battle; it scrolls
           past that. */
        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                int max = (int) (mLayout.getHeight() * 0.62f);
                if (max > 0) {
                    hSpec = MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST);
                }
                super.onMeasure(wSpec, hSpec);
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(inner, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(16));
        bg.setColor(Color.argb(215, 12, 14, 20));
        bg.setStroke(dp(1), Color.argb(110, 190, 200, 220));
        card.setBackground(bg);
        card.setPadding(dp(10), dp(8), dp(10), dp(10));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                return true;     /* the card itself is not "outside" -- don't close */
            }
        });
        return card;
    }

    /** A titled block in the drawer. Returns a holder the drawer* helpers add
     *  buttons to; they wrap onto a new row every `cols` buttons. */
    private LinearLayout drawerSection(LinearLayout inner, String title, int cols) {
        TextView tag = new TextView(this);
        tag.setText(title);
        tag.setTextColor(Color.argb(190, 165, 175, 190));
        tag.setTextSize(10);
        tag.setTypeface(tag.getTypeface(), Typeface.BOLD);
        tag.setPadding(dp(4), inner.getChildCount() == 0 ? 0 : dp(10), 0, dp(4));
        inner.addView(tag);

        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setTag(Integer.valueOf(cols));
        inner.addView(holder);
        return holder;
    }

    /** Append a button to a section, opening a new row when the current one is
     *  full. Fixed-size cells keep the grid honest without a layout pass. */
    private void drawerAdd(LinearLayout holder, Button b) {
        int cols = ((Integer) holder.getTag()).intValue();
        LinearLayout row;
        if (holder.getChildCount() == 0
                || ((LinearLayout) holder.getChildAt(holder.getChildCount() - 1)).getChildCount() >= cols) {
            row = newRow();
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = holder.getChildCount() == 0 ? 0 : dp(6);
            holder.addView(row, rlp);
        } else {
            row = (LinearLayout) holder.getChildAt(holder.getChildCount() - 1);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(92), dp(46));
        lp.rightMargin = dp(6);
        row.addView(b, lp);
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

    /** Round thumb target. Circles, not rectangles: a thumb lands by feel, and
     *  a round target reads the same from every direction. Sizes are all at or
     *  above the 48dp Android touch-target floor, primaries well above it. */
    private Button newRoundButton(String label, int accent, int sizePx, float sizeSp) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(sizeSp);
        b.setTypeface(b.getTypeface(), Typeface.BOLD);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setHapticFeedbackEnabled(true);
        b.setBackground(round(accent, false));
        b.setAlpha(0.85f);
        b.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return b;
    }

    private GradientDrawable round(int accent, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(active
                ? Color.argb(215, Color.red(accent) / 3, Color.green(accent) / 3, Color.blue(accent) / 3)
                : Color.argb(150, 8, 10, 14));
        bg.setStroke(dp(2), active ? accent : Color.argb(200, Color.red(accent),
                                                          Color.green(accent), Color.blue(accent)));
        return bg;
    }

    /** Drawer cell: a wide rounded rectangle, because these carry whole words. */
    private Button newDrawerButton(String label, int accent) {
        return newButton(label, accent, 12, dp(4), dp(2));
    }

    /** Add a round button to a thumb cluster, keeping the diameter newRoundButton
     *  already put on its layout params. */
    private void addToCluster(LinearLayout cluster, Button b) {
        ViewGroup.LayoutParams existing = b.getLayoutParams();
        int size = (existing != null && existing.width > 0) ? existing.width : dp(50);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = cluster.getChildCount() == 0 ? 0 : dp(8);
        cluster.addView(b, lp);
    }

    /** Short vibration so a press registers even when the button is under a
     *  thumb the player can't see past. Respects the system haptics setting. */
    private void tick(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** Press-and-hold button: the key (or mouse button) is down for exactly as
     *  long as the finger is, which is what modifier-style and repeatable
     *  commands need. `oval` picks which of the two shapes to redraw on press. */
    private void bindHold(final Button b, final int code, final boolean isMouse,
                          final int accent, final boolean oval) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    if (isMouse) nativeInjectSDLMouseButton(code, true);
                    else         nativeInjectSDLScancode(code, true);
                    v.setBackground(oval ? round(accent, true) : pill(accent, true));
                    v.setAlpha(1.0f);
                    tick(v);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (isMouse) nativeInjectSDLMouseButton(code, false);
                    else         nativeInjectSDLScancode(code, false);
                    v.setBackground(oval ? round(accent, false) : pill(accent, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
    }

    /** Tap button: runs an action on press. `keepOpen` marks the commands you
     *  normally fire several times in a row (cyclers, groups, Help), which do
     *  not close the drawer behind them. */
    private void bindTap(final Button b, final int accent, final Runnable action,
                         final boolean keepOpen, final boolean oval) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    action.run();
                    v.setBackground(oval ? round(accent, true) : pill(accent, true));
                    v.setAlpha(1.0f);
                    tick(v);
                    if (!keepOpen) setDrawerOpen(false);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.setBackground(oval ? round(accent, false) : pill(accent, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
    }

    /** Round cluster button that holds a key down while pressed. */
    private void addRoundKey(LinearLayout cluster, String label, int scancode,
                             int accent, int size) {
        Button b = newRoundButton(label, accent, size, 13);
        bindHold(b, scancode, false, accent, true);
        addToCluster(cluster, b);
    }

    /** Round cluster button that fires an action. */
    private void addRoundAction(LinearLayout cluster, String label, int accent,
                                int size, Runnable action) {
        Button b = newRoundButton(label, accent, size, 14);
        bindTap(b, accent, action, true, true);
        addToCluster(cluster, b);
    }

    /** `keepOpen` is for the commands you tap repeatedly -- cycling formation,
     *  tactics or the selection -- which would be miserable if every press shut
     *  the drawer. Everything else is a one-shot order, so the drawer closes and
     *  hands the screen back to the battle. */
    private void drawerKey(LinearLayout holder, String label, final int scancode,
                           int accent, boolean keepOpen) {
        Button b = newDrawerButton(label, accent);
        bindTap(b, accent, new Runnable() {
            @Override public void run() {
                nativeInjectSDLScancode(scancode, true);
                nativeInjectSDLScancode(scancode, false);
            }
        }, keepOpen, false);
        drawerAdd(holder, b);
    }

    private void drawerKeyMouse(LinearLayout holder, String label, int button, int accent) {
        Button b = newDrawerButton(label, accent);
        bindHold(b, button, true, accent, false);
        drawerAdd(holder, b);
    }

    private void drawerAction(LinearLayout holder, String label, int accent,
                              boolean keepOpen, Runnable action) {
        Button b = newDrawerButton(label, accent);
        bindTap(b, accent, action, keepOpen, false);
        drawerAdd(holder, b);
    }

    /** Irreversible orders (Scuttle, Kamikaze) need a deliberate long-press:
     *  a stray tap on a crowded overlay must not cost you a fleet. */
    private void drawerDanger(LinearLayout holder, final String label,
                              final int scancode, final String what) {
        final Button b = newDrawerButton(label, COL_DANGER);
        b.setOnTouchListener(new View.OnTouchListener() {
            private final Handler h = new Handler(getMainLooper());
            private final Runnable fire = new Runnable() {
                @Override public void run() {
                    nativeInjectSDLScancode(scancode, true);
                    nativeInjectSDLScancode(scancode, false);
                    b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    toast(what + " ordered");
                    setDrawerOpen(false);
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
        drawerAdd(holder, b);
    }

    /** Hot-key group N: tap recalls the group, long-press assigns the current
     *  selection to it -- the touch equivalent of digit / Ctrl+digit. */
    private void drawerGroup(LinearLayout holder, final int n) {
        final int scancode = SC_1 + (n - 1);
        final Button b = newDrawerButton(String.valueOf(n), COL_GROUP);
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
        drawerAdd(holder, b);
    }

    /** The big one, nearest the corner: a normal click, unless attack-mode is
     *  on, in which case it force-attacks (Ctrl+Shift+LMB) at the cursor. */
    private void addLmbButton(LinearLayout cluster) {
        Button b = newRoundButton("Tap", COL_INPUT, dp(62), 15);
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    if (atkMode) nativeForceAttack();
                    else         nativeInjectSDLMouseButton(SDL_BUTTON_LEFT, true);
                    v.setBackground(round(COL_INPUT, true));
                    v.setAlpha(1.0f);
                    tick(v);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (!atkMode) nativeInjectSDLMouseButton(SDL_BUTTON_LEFT, false);
                    v.setBackground(round(COL_INPUT, false));
                    v.setAlpha(0.85f);
                }
                return true;
            }
        });
        addToCluster(cluster, b);
    }

    /** Shift as a latch rather than a hold (see shiftLatched). */
    private void addShiftButton(LinearLayout cluster) {
        shiftBtn = newRoundButton("⇧", COL_INPUT, dp(50), 16);
        shiftBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    setShiftLatched(!shiftLatched);
                    tick(v);
                }
                return true;
            }
        });
        addToCluster(cluster, shiftBtn);
    }

    private void setShiftLatched(boolean on) {
        if (shiftLatched == on) return;
        shiftLatched = on;
        nativeInjectSDLScancode(SC_LSHIFT, on);
        if (shiftBtn != null) {
            shiftBtn.setBackground(round(COL_INPUT, on));
            shiftBtn.setAlpha(on ? 1.0f : 0.85f);
        }
    }

    /** Attack-mode latch: turns the Tap button (and a drag on the game surface)
     *  into a force-attack until pressed again. Glows red while armed. */
    private void addAtkButton(LinearLayout cluster) {
        atkBtn = newRoundButton("Atk", COL_ORDER, dp(56), 14);
        atkBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    atkMode = !atkMode;
                    nativeSetAtkMode(atkMode);
                    atkBtn.setBackground(round(atkMode ? COL_DANGER : COL_ORDER, atkMode));
                    atkBtn.setAlpha(atkMode ? 1.0f : 0.85f);
                    tick(v);
                }
                return true;
            }
        });
        addToCluster(cluster, atkBtn);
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
          + "RIGHT THUMB -- act\n"
          + "  Tap           click at the cursor\n"
          + "  Move          movement disk for the selection\n"
          + "  Atk           latches force-attack: Tap and drags attack\n"
          + "  ⋯             open the drawer\n\n"
          + "LEFT THUMB -- look\n"
          + "  Sens          sensors manager\n"
          + "  Bld           build manager\n"
          + "  Focus         focus the camera on the selection\n"
          + "  ⇧             latches Shift on (add to selection); tap to release\n"
          + "  ▾ / ▴         hide or show both clusters\n\n"
          + "DRAWER\n"
          + "  Orders        dock, harvest, ship special, cancel last order\n"
          + "  Kamikaze / Scuttle  hold to confirm -- a tap won't fire them\n"
          + "  Fleet         research, launch, formation, tactics, RMB, menu\n"
          + "  Select        mothership, all visible, prev/next, deselect\n"
          + "  Groups        tap a number to recall, hold it to assign\n\n"
          + "The drawer shuts by itself after a one-shot order, and stays open\n"
          + "for the commands you repeat (formation, tactics, groups). Tap\n"
          + "anywhere outside it to close it.";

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
                if (leftCluster != null && rightCluster != null) {
                    boolean inMenu;
                    try { inMenu = nativeIsInMenu(); }
                    catch (Throwable t) { inMenu = true; }
                    if (inMenu != lastInMenu) {
                        lastInMenu = inMenu;
                        showClusters(!inMenu);
                        if (inMenu) {
                            /* Leaving gameplay with a latch still armed would
                               strand a modifier down inside the menus, and an
                               order wheel would be pointing at a battle that
                               isn't on screen any more. */
                            setShiftLatched(false);
                            setDrawerOpen(false);
                            closeOrderWheel();
                        }
                    }
                }
                if (overlayPoll != null) overlayPoll.postDelayed(this, 250);
            }
        };
        showClusters(false);                         /* hidden at boot (main menu) */
        overlayPoll.postDelayed(poll, 500);
    }

    private void showClusters(boolean on) {
        int vis = on ? View.VISIBLE : View.GONE;
        if (leftCluster  != null) leftCluster.setVisibility(vis);
        if (rightCluster != null) rightCluster.setVisibility(vis);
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
