/*=============================================================================
    Name    : gok_touch.c
    Purpose : Android touch layer: direct-touch gestures in the game view and
              the native side of the on-screen HUD (HomeworldActivity.java).

    Gestures in live gameplay (the finger IS the pointer, no trackpad cursor):
        tap                 select the ship under the finger (or issue the
                            armed ATK/GRD order on it)
        double-tap          select every own ship of that type on screen
        triple-tap          focus the camera on the selection
        drag                band-select from where the finger landed
        long-press          context menu for the selection
        2-finger drag/pinch orbit / zoom the camera
        3-finger drag       pan across space
    In the movement disk (MOVE) a drag only aims; the HUD's Confirm button
    issues the order and its altitude slider sets the height.

    Menus / front-end: direct pointer (press on finger-down, release on up).

    Threading: SDL touch events and gokTouchPerFrame() run on the game thread.
    JNI entry points run on the Android UI thread and must never touch engine
    state: they queue SDL events that gokHandleUserEvent() runs later.
=============================================================================*/

#ifdef __ANDROID__

#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include <SDL2/SDL.h>

#include "Camera.h"
#include "FEFlow.h"
#include "Formation.h"
#include "Globals.h"
#include "InfoOverlay.h"
#include "Key.h"
#include "main.h"
#include "mainrgn.h"
#include "mouse.h"
#include "ObjTypes.h"
#include "PiePlate.h"
#include "Select.h"
#include "SoundEvent.h"
#include "Universe.h"
#include "NIS.h"
#include "Subtitle.h"
#include "gok_ui.h"

extern void gokCameraPanScreen(float dxPixels, float dyPixels);  /* CameraCommand.c */
extern void gokCameraFocusSelection(void);                       /* mainrgn.c */
extern void mrRightClickMenu(void);                              /* mainrgn.c */
extern bool32 universePause;
extern real32 pieMaxMoveVertical;                               /* PiePlate.c */

/* TRUE only in live gameplay with no front-end screen/dialog on top. */
#define GOK_IN_GAMEPLAY() (gameIsRunning && feMenuLevel == 0 && feStackIndex == 0)

/* Tap modes armed from the HUD (ATK / GRD toggles). */
#define GOK_TAP_NORMAL  0
#define GOK_TAP_ATTACK  1
#define GOK_TAP_GUARD   2

/* Gesture tuning. Distances are fractions of the logical window width. */
#define GOK_TAP_MOVE_FRAC     0.015f   /* finger travel that turns a tap into a drag */
#define GOK_TAP_MAX_MS        350      /* longest press still counted as a tap       */
#define GOK_MULTITAP_MS       400      /* max gap between taps of a double/triple    */
#define GOK_MULTITAP_FRAC     0.05f    /* max distance between taps of a multi-tap   */
#define GOK_LONGPRESS_MS      500      /* hold time for the context menu             */

/* User-event codes for work queued from the UI thread (outside CID_*). */
#define GOK_UEV_MOVE_SHIPS    0x474F4B01
#define GOK_UEV_SHOW_CURSOR   0x474F4B02
#define GOK_UEV_MOVE_CONFIRM  0x474F4B03
#define GOK_UEV_MOVE_CANCEL   0x474F4B04
#define GOK_UEV_ALTITUDE      0x474F4B05
#define GOK_UEV_LONG_PRESS    0x474F4B06
#define GOK_UEV_SELECT_TYPE   0x474F4B07
#define GOK_UEV_COMMAND       0x474F4B08
#define GOK_UEV_LMB           0x474F4B09   /* cursor mode: data1 1 = press, 0 = release */
#define GOK_UEV_RMB_MENU      0x474F4B0A   /* cursor mode: right click (orders menu)    */

/* Cursor-only mode: one finger moves the pointer like a trackpad (no select,
   no band, no long-press); the HUD's click buttons do the clicking. */
#define GOK_CURSOR_SPEED      1.25f

/* HUD command-grid / formation-bar orders (nativeCommand ids). Formations
   0..6 match DELTA_FORMATION..CUSTOM_FORMATION. */
#define GOK_CMD_FORMATION_LAST 6
#define GOK_CMD_HARVEST       10
#define GOK_CMD_RETIRE        11
#define GOK_CMD_SCUTTLE       12
#define GOK_CMD_DOCK          13
#define GOK_CMD_STOP          14
#define GOK_CMD_LAUNCH        15

/*-----------------------------------------------------------------------------
    Touch state (game thread only, except gokTapMode which the UI thread sets)
-----------------------------------------------------------------------------*/
static int          gokTouchCount = 0;
static SDL_FingerID gokFingerId[2] = { 0, 0 };
static float        gokFingerX[2] = { 0.0f, 0.0f };
static float        gokFingerY[2] = { 0.0f, 0.0f };

/* single finger */
static Uint32       gokDownMs = 0;
static float        gokDownX = 0.0f, gokDownY = 0.0f;   /* normalized */
static bool32       gokMoved = FALSE;          /* travelled past the tap threshold */
static bool32       gokBand = FALSE;           /* LMB held for a band-select        */
static bool32       gokLongFired = FALSE;      /* long-press menu already opened    */
static bool32       gokMultiFinger = FALSE;    /* a 2nd finger joined this gesture  */
static bool32       gokMenuPointer = FALSE;    /* menu direct-pointer press held    */

/* multi-tap */
static int          gokTapCount = 0;
static Uint32       gokLastTapMs = 0;
static float        gokLastTapX = 0.0f, gokLastTapY = 0.0f;

/* camera gestures */
static bool32       gokTouchCamera = FALSE;
static int          gokGestureMode = 0;        /* 0 undecided, 1 orbit, 2 zoom */
static float        gokStartDist = 0.0f, gokStartCenX = 0.0f, gokStartCenY = 0.0f;
static float        gokZoomStep = 0.0f;
static float        gokPinchPrevDist = 0.0f;
static float        gokCentroidPrevX = 0.0f, gokCentroidPrevY = 0.0f;
static bool32       gokPanActive = FALSE;
static float        gokPanPrevX = 0.0f, gokPanPrevY = 0.0f;

/* armed tap mode + the modifiers a click/band is holding */
static volatile int gokTapMode = GOK_TAP_NORMAL;
static volatile int gokCursorOnly = 0;          /* set by the UI thread */
static bool32       gokCursorGesture = FALSE;   /* this one-finger gesture drives the cursor */
static float        gokCursorPrevX = 0.0f, gokCursorPrevY = 0.0f;
static float        gokCursorFracX = 0.0f, gokCursorFracY = 0.0f;  /* sub-pixel carry */
static bool32       gokLmbHeld = FALSE;         /* click button held (cursor mode) */
static bool32       gokHeldCtrl = FALSE, gokHeldShift = FALSE, gokHeldGuard = FALSE;

/* frame-delayed releases, so the engine sees press and release in separate
   frames (and the modifiers still held when it handles the release) */
static int          gokLmbUpFrames = 0;
static int          gokModUpFrames = 0;
static int          gokSelectTypeFrames = 0;   /* double-tap: run after the click */

static void gokPushUserEvent(Sint32 code, intptr_t arg)
{
    SDL_Event ev;
    SDL_zero(ev);
    ev.type       = SDL_USEREVENT;
    ev.user.code  = code;
    ev.user.data1 = (void *)arg;
    SDL_PushEvent(&ev);
}

/*-----------------------------------------------------------------------------
    Small helpers
-----------------------------------------------------------------------------*/
static sdword gokToPxX(float nx)
{
    sdword x = (sdword)(nx * (float)MAIN_WindowWidth);
    if (x < 0) x = 0;
    if (x > MAIN_WindowWidth - 1) x = MAIN_WindowWidth - 1;
    return x;
}

static sdword gokToPxY(float ny)
{
    sdword y = (sdword)(ny * (float)MAIN_WindowHeight);
    if (y < 0) y = 0;
    if (y > MAIN_WindowHeight - 1) y = MAIN_WindowHeight - 1;
    return y;
}

static void gokPointerTo(float nx, float ny)
{
    mousePositionSet(gokToPxX(nx), gokToPxY(ny));
    mouseCursorShow();
    mouseClipToRect(NULL);
}

static float gokDistPx(float ax, float ay, float bx, float by)
{
    float dx = (ax - bx) * (float)MAIN_WindowWidth;
    float dy = (ay - by) * (float)MAIN_WindowHeight;
    return SDL_sqrtf(dx * dx + dy * dy);
}

static float gokPinchDistance(void)
{
    return gokDistPx(gokFingerX[0], gokFingerY[0], gokFingerX[1], gokFingerY[1]);
}

static int gokTouchCentroid(SDL_TouchID tid, float *cx, float *cy)
{
    int nf = SDL_GetNumTouchFingers(tid);
    int i;
    float sx = 0.0f, sy = 0.0f;
    if (nf <= 0) return 0;
    for (i = 0; i < nf; i++)
    {
        SDL_Finger *f = SDL_GetTouchFinger(tid, i);
        if (f != NULL) { sx += f->x; sy += f->y; }
    }
    *cx = (sx / (float)nf) * (float)MAIN_WindowWidth;
    *cy = (sy / (float)nf) * (float)MAIN_WindowHeight;
    return nf;
}

static void gokCameraAnchor(void)
{
    gokPinchPrevDist = gokPinchDistance();
    gokCentroidPrevX = (gokFingerX[0] + gokFingerX[1]) * 0.5f * (float)MAIN_WindowWidth;
    gokCentroidPrevY = (gokFingerY[0] + gokFingerY[1]) * 0.5f * (float)MAIN_WindowHeight;
    gokStartDist = gokPinchPrevDist;
    gokStartCenX = gokCentroidPrevX;
    gokStartCenY = gokCentroidPrevY;
    gokGestureMode = 0;
    gokZoomStep = 0.0f;
}

/* Hold the modifiers for the armed tap mode. bandBox: a drag, not a click. */
static void gokHoldModifiers(bool32 bandBox)
{
    switch (gokTapMode)
    {
        case GOK_TAP_ATTACK:
            /* Click: CTRL+SHIFT force-attacks the ship under the pointer.
               Band: CTRL only -- the CTRL-bandbox branch drops friendlies from
               the targets, CTRL+SHIFT would attack our own ships too. */
            keyPressDown(CONTROLKEY);
            gokHeldCtrl = TRUE;
            if (!bandBox)
            {
                keyPressDown(SHIFTKEY);
                gokHeldShift = TRUE;
            }
            break;
        case GOK_TAP_GUARD:
            keyPressDown(GKEY);                    /* guardKeyIsHit() */
            gokHeldGuard = TRUE;
            break;
        default:
            break;
    }
}

static void gokReleaseModifiers(void)
{
    if (gokHeldShift) keyPressUp(SHIFTKEY);
    if (gokHeldCtrl)  keyPressUp(CONTROLKEY);
    if (gokHeldGuard) keyPressUp(GKEY);
    gokHeldCtrl = gokHeldShift = gokHeldGuard = FALSE;
}

/* A left click at the current pointer, released a couple of frames later. */
static void gokClick(void)
{
    gokHoldModifiers(FALSE);
    mouseLClick();
    keyPressDown(LMOUSE_BUTTON);
    gokLmbUpFrames = 2;
    gokModUpFrames = 4;
}

/* Native menus: click at a logical point (the control's own spot). */
void gokUiClickAt(int x, int y)
{
    mousePositionSet(x, y);
    mouseLClick();
    keyPressDown(LMOUSE_BUTTON);
    gokLmbUpFrames = 2;
}

/* Native menus: drive the mouse over an engine-drawn view (0 down, 1 move, 2 up). */
void gokUiMouse(int action, int x, int y)
{
    mousePositionSet(x, y);
    if (action == 0)
    {
        gokLmbUpFrames = 0;
        mouseLClick();
        keyPressDown(LMOUSE_BUTTON);
    }
    else if (action == 2)
    {
        keyPressUp(LMOUSE_BUTTON);
    }
}

/* Double-tap: keep only own ships of the tapped ship's type, from all of
   them on screen. */
static void gokSelectSameTypeOnScreen(void)
{
    rectangle fullScreen;
    MaxSelection all;
    ShipType type;

    if (selSelected.numShips <= 0 || universe.curPlayerPtr == NULL) return;
    if (selSelected.ShipPtr[0]->playerowner != universe.curPlayerPtr) return;
    type = selSelected.ShipPtr[0]->shiptype;

    fullScreen.x0 = 0;
    fullScreen.y0 = 0;
    fullScreen.x1 = MAIN_WindowWidth;
    fullScreen.y1 = MAIN_WindowHeight;
    selRectSelect(&(universe.mainCameraCommand.actualcamera), &fullScreen);
    selSelectionCopy((MaxAnySelection *)&all, (MaxAnySelection *)&selSelected);
    selSelectionCopyByType(&selSelected, &all, type);
    selSelecting.numTargets = 0;
    ioUpdateShipTotals();
    soundEvent(NULL, UI_Click);
}

/*-----------------------------------------------------------------------------
    Name        : gokTouchReset
    Description : Forget any gesture and release everything it holds. Called
                  when the app goes to the background: fingers down then may
                  never deliver FINGERUP.
-----------------------------------------------------------------------------*/
void gokTouchReset(void)
{
    if (gokTouchCamera) keyPressUp(RMOUSE_BUTTON);
    if (gokBand || gokMenuPointer || gokLmbHeld || gokLmbUpFrames > 0) keyPressUp(LMOUSE_BUTTON);
    gokLmbHeld = FALSE;
    gokCursorGesture = FALSE;
    gokReleaseModifiers();
    gokTouchCount = 0;
    gokTouchCamera = FALSE;
    gokBand = FALSE;
    gokMenuPointer = FALSE;
    gokMoved = FALSE;
    gokLongFired = FALSE;
    gokMultiFinger = FALSE;
    gokPanActive = FALSE;
    gokGestureMode = 0;
    gokTapCount = 0;
    gokLmbUpFrames = 0;
    gokModUpFrames = 0;
    gokSelectTypeFrames = 0;
}

/*-----------------------------------------------------------------------------
    Finger events
-----------------------------------------------------------------------------*/
static void gokFingerDown(const SDL_TouchFingerEvent *tf)
{
    if (gokTouchCount < 2)
    {
        gokFingerId[gokTouchCount] = tf->fingerId;
        gokFingerX[gokTouchCount]  = tf->x;
        gokFingerY[gokTouchCount]  = tf->y;
    }
    gokTouchCount++;

    if (mouseDisabled)
    {
        return;
    }

    if (gokTouchCount == 1)
    {
        gokDownMs      = SDL_GetTicks();
        gokDownX       = tf->x;
        gokDownY       = tf->y;
        gokMoved       = FALSE;
        gokBand        = FALSE;
        gokLongFired   = FALSE;
        gokMultiFinger = FALSE;
        gokMenuPointer = FALSE;
        gokCursorGesture = FALSE;

        if (gokCursorOnly && GOK_IN_GAMEPLAY())
        {                                   /* trackpad: the pointer stays where it is */
            gokCursorGesture = TRUE;
            gokLongFired = TRUE;            /* no long-press menu, no tap */
            gokCursorPrevX = tf->x;
            gokCursorPrevY = tf->y;
            gokCursorFracX = gokCursorFracY = 0.0f;
            mouseCursorShow();
            return;
        }

        gokPointerTo(tf->x, tf->y);         /* the finger is the pointer */
        if (!GOK_IN_GAMEPLAY())
        {                                   /* menus: press now, click on release */
            mouseLClick();
            keyPressDown(LMOUSE_BUTTON);
            gokMenuPointer = TRUE;
        }
    }
    else if (gokTouchCount == 2)
    {                                       /* second finger: camera orbit/zoom */
        gokMultiFinger = TRUE;
        if (gokBand || gokMenuPointer)
        {
            keyPressUp(LMOUSE_BUTTON);
            gokBand = FALSE;
            gokMenuPointer = FALSE;
            gokModUpFrames = 3;
        }
        keyPressDown(RMOUSE_BUTTON);
        gokTouchCamera = TRUE;
        gokCameraAnchor();
    }
    else if (gokTouchCount == 3 && gameIsRunning)
    {                                       /* third finger: pan */
        float cx, cy;
        if (gokTouchCentroid(tf->touchId, &cx, &cy) >= 3)
        {
            gokPanPrevX = cx;
            gokPanPrevY = cy;
            gokPanActive = TRUE;
            gokGestureMode = 0;
        }
    }
}

static void gokFingerMotion(const SDL_TouchFingerEvent *tf)
{
    int i;
    for (i = 0; i < 2 && i < gokTouchCount; i++)
    {
        if (gokFingerId[i] == tf->fingerId)
        {
            gokFingerX[i] = tf->x;
            gokFingerY[i] = tf->y;
        }
    }
    if (mouseDisabled)
    {
        return;
    }

    if (gokTouchCount == 1 && !gokMultiFinger && gokCursorGesture)
    {                                       /* trackpad: relative pointer motion */
        float dx = (tf->x - gokCursorPrevX) * (float)MAIN_WindowWidth  * GOK_CURSOR_SPEED + gokCursorFracX;
        float dy = (tf->y - gokCursorPrevY) * (float)MAIN_WindowHeight * GOK_CURSOR_SPEED + gokCursorFracY;
        sdword ix = (sdword)dx, iy = (sdword)dy;
        sdword nx = mouseCursorX() + ix, ny = mouseCursorY() + iy;
        gokCursorFracX = dx - (float)ix;
        gokCursorFracY = dy - (float)iy;
        gokCursorPrevX = tf->x;
        gokCursorPrevY = tf->y;
        gokMoved = TRUE;
        if (nx < 0) nx = 0;
        if (ny < 0) ny = 0;
        if (nx > MAIN_WindowWidth - 1)  nx = MAIN_WindowWidth - 1;
        if (ny > MAIN_WindowHeight - 1) ny = MAIN_WindowHeight - 1;
        mousePositionSet(nx, ny);
        mouseCursorShow();
        mouseClipToRect(NULL);
        return;
    }

    if (gokTouchCount == 1 && !gokMultiFinger)
    {
        if (!gokMoved &&
            gokDistPx(tf->x, tf->y, gokDownX, gokDownY) > GOK_TAP_MOVE_FRAC * (float)MAIN_WindowWidth)
        {
            gokMoved = TRUE;
            if (GOK_IN_GAMEPLAY() && !gokMenuPointer && !gokLongFired
                && piePointSpecMode == PSM_Idle)
            {                               /* drag in the game view: band-select from the landing point */
                gokPointerTo(gokDownX, gokDownY);
                gokHoldModifiers(TRUE);
                mouseLClick();
                keyPressDown(LMOUSE_BUTTON);
                gokBand = TRUE;
            }
        }
        gokPointerTo(tf->x, tf->y);         /* band corner / disk aim / menu slide */
        return;
    }

    if (gokTouchCamera && gokTouchCount == 2)
    {
        float dist   = gokPinchDistance();
        float cenX   = (gokFingerX[0] + gokFingerX[1]) * 0.5f * (float)MAIN_WindowWidth;
        float cenY   = (gokFingerY[0] + gokFingerY[1]) * 0.5f * (float)MAIN_WindowHeight;
        float commit = 0.015f * (float)MAIN_WindowWidth;
        float zstep  = 0.025f * (float)MAIN_WindowWidth;

        if (gokGestureMode == 0)
        {                                   /* classify by NET change since the start */
            float distFromStart = SDL_fabsf(dist - gokStartDist);
            float panFromStart  = SDL_sqrtf((cenX - gokStartCenX) * (cenX - gokStartCenX) +
                                            (cenY - gokStartCenY) * (cenY - gokStartCenY));
            if (distFromStart > commit || panFromStart > commit)
                gokGestureMode = (distFromStart > panFromStart) ? 2 : 1;
        }
        if (gokGestureMode == 1)
        {                                   /* orbit: RMB held, Camera.c reads camMouseX/Y */
            camMouseX -= (sdword)((cenX - gokCentroidPrevX) * 0.60f);
            camMouseY -= (sdword)((cenY - gokCentroidPrevY) * 0.60f);
        }
        else if (gokGestureMode == 2)
        {                                   /* zoom: mouse wheel steps */
            gokZoomStep += dist - gokPinchPrevDist;
            while (gokZoomStep >  zstep) { keyPressDown(FLYWHEEL_UP);   gokZoomStep -= zstep; }
            while (gokZoomStep < -zstep) { keyPressDown(FLYWHEEL_DOWN); gokZoomStep += zstep; }
        }
        gokPinchPrevDist = dist;
        gokCentroidPrevX = cenX;
        gokCentroidPrevY = cenY;
        return;
    }

    if (gokPanActive && gokTouchCount >= 3 && gameIsRunning)
    {
        float cx, cy;
        if (gokTouchCentroid(tf->touchId, &cx, &cy) >= 3)
        {
            gokCameraPanScreen(cx - gokPanPrevX, cy - gokPanPrevY);
            gokPanPrevX = cx;
            gokPanPrevY = cy;
        }
    }
}

/* A clean single-finger tap in live gameplay. */
static void gokTap(float x, float y)
{
    Uint32 now = SDL_GetTicks();

    if (piePointSpecMode != PSM_Idle)
    {                                       /* movement disk: a tap only aims (Confirm issues) */
        gokTapCount = 0;
        return;
    }

    if ((now - gokLastTapMs) <= GOK_MULTITAP_MS &&
        gokDistPx(x, y, gokLastTapX, gokLastTapY) <= GOK_MULTITAP_FRAC * (float)MAIN_WindowWidth)
        gokTapCount++;
    else
        gokTapCount = 1;
    gokLastTapMs = now;
    gokLastTapX  = x;
    gokLastTapY  = y;

    if (gokTapCount == 1 || gokTapMode != GOK_TAP_NORMAL)
    {
        gokClick();                         /* select / armed order */
    }
    else if (gokTapCount == 2)
    {
        gokSelectTypeFrames = 3;            /* after the first click's selection settles */
    }
    else
    {
        gokCameraFocusSelection();
        gokTapCount = 0;
    }
}

static void gokFingerUp(const SDL_TouchFingerEvent *tf)
{
    /* keep slot 0 bound to a finger that is still down */
    if (gokTouchCount >= 2 && gokFingerId[0] == tf->fingerId)
    {
        gokFingerId[0] = gokFingerId[1];
        gokFingerX[0]  = gokFingerX[1];
        gokFingerY[0]  = gokFingerY[1];
    }
    if (gokTouchCount > 0) gokTouchCount--;

    if (gokPanActive && gokTouchCount < 3)
    {                                       /* back to orbit/zoom with the remaining two */
        gokPanActive = FALSE;
        if (gokTouchCount == 2)
        {
            SDL_Finger *f0 = SDL_GetTouchFinger(tf->touchId, 0);
            SDL_Finger *f1 = SDL_GetTouchFinger(tf->touchId, 1);
            if (f0 != NULL && f1 != NULL)
            {
                gokFingerId[0] = f0->id; gokFingerX[0] = f0->x; gokFingerY[0] = f0->y;
                gokFingerId[1] = f1->id; gokFingerX[1] = f1->x; gokFingerY[1] = f1->y;
                gokCameraAnchor();
            }
        }
    }
    if (gokTouchCount < 2 && gokTouchCamera)
    {
        keyPressUp(RMOUSE_BUTTON);
        gokTouchCamera = FALSE;
        gokGestureMode = 0;
    }
    if (gokTouchCount != 0)
    {
        return;
    }

    if (gokMenuPointer)
    {                                       /* menu click: release under the finger */
        gokPointerTo(tf->x, tf->y);
        keyPressUp(LMOUSE_BUTTON);
        gokMenuPointer = FALSE;
    }
    else if (gokBand)
    {                                       /* close the band; modifiers a few frames later */
        keyPressUp(LMOUSE_BUTTON);
        gokBand = FALSE;
        gokModUpFrames = 3;
        gokTapCount = 0;
    }
    else if (!mouseDisabled && GOK_IN_GAMEPLAY() && !gokMoved && !gokLongFired
             && !gokMultiFinger && (SDL_GetTicks() - gokDownMs) <= GOK_TAP_MAX_MS)
    {
        gokTap(tf->x, tf->y);
    }
    else
    {
        gokTapCount = 0;
    }
    gokMultiFinger = FALSE;
    gokCursorGesture = FALSE;
}

void gokTouchEvent(const SDL_Event *ev)
{
    switch (ev->type)
    {
        case SDL_FINGERDOWN:   gokFingerDown(&ev->tfinger);   break;
        case SDL_FINGERMOTION: gokFingerMotion(&ev->tfinger); break;
        case SDL_FINGERUP:     gokFingerUp(&ev->tfinger);     break;
        default: break;
    }
}

/*-----------------------------------------------------------------------------
    HUD snapshot: built on the game thread, read by the UI thread.
    Format: inMenu|paused|moveMode|numSelected|healthPct|RU|groupMask|summary
-----------------------------------------------------------------------------*/
static SDL_mutex *gokHudLock = NULL;
static char       gokHudText[1024] = "1|0|0|0|0|0|0|-1|-1|0||";
static int        gokHudFrame = 0;

/* Game strings are Latin-1 (accented French/German/Italian names); JNI's
   NewStringUTF needs valid UTF-8, so convert while appending. */
static void gokAppendLatin1(char *dst, size_t size, const char *src)
{
    size_t len = strlen(dst);
    if (src == NULL) src = "?";
    for (; *src != '\0' && len + 3 < size; src++)
    {
        unsigned char c = (unsigned char)*src;
        if (c < 0x80)
        {
            dst[len++] = (c == '|' || c < 0x20) ? ' ' : (char)c;
        }
        else
        {
            dst[len++] = (char)(0xC0 | (c >> 6));
            dst[len++] = (char)(0x80 | (c & 0x3F));
        }
    }
    dst[len] = '\0';
}

static void gokHudBuild(void)
{
    char buf[sizeof(gokHudText)];
    char summary[256] = "";
    int inMenu = GOK_IN_GAMEPLAY() ? 0 : 1;
    int numSel = 0, healthPct = 0, ru = 0, groups = 0, i;
    int tactics = -1, formation = -1;

    if (!inMenu)
    {
        sdword typeCount[TOTAL_NUM_SHIPS];
        real32 hp = 0.0f, hpMax = 0.0f;
        int shown = 0, kinds = 0;

        memset(typeCount, 0, sizeof(typeCount));
        for (i = 0; i < selSelected.numShips; i++)
        {
            Ship *ship = selSelected.ShipPtr[i];
            if (ship == NULL) continue;
            numSel++;
            if (ship->shiptype >= 0 && ship->shiptype < TOTAL_NUM_SHIPS)
                typeCount[ship->shiptype]++;
            if (ship->staticinfo != NULL)
            {
                hp    += ship->health;
                hpMax += ((ShipStaticInfo *)ship->staticinfo)->maxhealth;
            }
        }
        if (hpMax > 0.0f)
        {
            healthPct = (int)(100.0f * hp / hpMax + 0.5f);
            if (healthPct > 100) healthPct = 100;
        }
        for (i = 0; i < TOTAL_NUM_SHIPS; i++)
        {
            if (typeCount[i] > 0) kinds++;
        }
        /* the two most numerous types, then "+N more" */
        while (shown < 2 && shown < kinds)
        {
            int best = -1;
            for (i = 0; i < TOTAL_NUM_SHIPS; i++)
            {
                if (typeCount[i] > 0 && (best < 0 || typeCount[i] > typeCount[best])) best = i;
            }
            if (best < 0) break;
            {
                size_t len = strlen(summary);
                snprintf(summary + len, sizeof(summary) - len, "%s%d ",
                         shown ? " \xC2\xB7 " : "", (int)typeCount[best]);
                gokAppendLatin1(summary, sizeof(summary), ShipTypeToNiceStr((ShipType)best));
            }
            typeCount[best] = -typeCount[best];      /* mark as shown */
            shown++;
        }
        if (kinds > shown)
        {
            size_t len = strlen(summary);
            snprintf(summary + len, sizeof(summary) - len, " +%d more", kinds - shown);
        }

        if (universe.curPlayerPtr != NULL) ru = universe.curPlayerPtr->resourceUnits;
        if (selSelected.numShips > 0 && selSelected.ShipPtr[0] != NULL)
        {
            Ship *first = selSelected.ShipPtr[0];
            tactics = (int)first->tacticstype;
            if (first->formationcommand != NULL)
                formation = (int)first->formationcommand->formation.formationtype;
        }
        for (i = 0; i < 10; i++)
        {                                             /* groups 1..9,0 -> bits 0..9 */
            if (selHotKeyGroup[(i + 1) % 10].numShips > 0) groups |= 1 << i;
        }
    }

    /* cinematic (letterbox) and the Fleet Command subtitle shown natively */
    {
        bool32 cinema = nisIsRunning || nisFullyScissored || nisScissorFade > 0.0f;
        char sub[400];
        size_t sl = 0;
        subregion *sr = &subRegion[STR_LetterboxBar];
        sub[0] = '\0';
        if (!cinema && sr->bEnabled)
        {
            sdword c;
            for (c = 0; c < sr->cardIndex && sl + 2 < sizeof(sub); c++)
            {
                const char *t = sr->card[c].text;
                if (t == NULL) continue;
                if (sl > 0) sub[sl++] = ' ';
                for (; *t && sl + 1 < sizeof(sub); t++)
                {
                    char ch = *t;
                    if (ch == '|' || ch == '\n' || ch == '\r') ch = ' ';
                    sub[sl++] = ch;
                }
            }
            sub[sl] = '\0';
        }
        {
            /* tutorial instructions: shown in the native banner, not the engine box */
            extern sdword tutTextVisible;
            extern regionhandle tutTextRegion;
            if (!cinema && tutTextVisible && tutTextRegion != NULL && tutTextRegion->atom != NULL
                && ((featom *)tutTextRegion->atom)->pData != NULL)
            {
                const char *t = (const char *)((featom *)tutTextRegion->atom)->pData;
                sl = 0;
                for (; *t && sl + 1 < sizeof(sub); t++)
                {
                    char ch = *t;
                    if (ch == '|' || ch == '\n' || ch == '\r') ch = ' ';
                    sub[sl++] = ch;
                }
                sub[sl] = '\0';
            }
        }
        snprintf(buf, sizeof(buf), "%d|%d|%d|%d|%d|%d|%d|%d|%d|%d|%s|%s",
                 inMenu, universePause ? 1 : 0,
                 (!inMenu && piePointSpecMode != PSM_Idle) ? 1 : 0,
                 numSel, healthPct, ru, groups, tactics, formation, cinema ? 1 : 0, sub, summary);
    }

    if (gokHudLock == NULL) gokHudLock = SDL_CreateMutex();
    if (gokHudLock != NULL && SDL_LockMutex(gokHudLock) == 0)
    {
        memcpy(gokHudText, buf, sizeof(buf));
        SDL_UnlockMutex(gokHudLock);
    }
}

/*-----------------------------------------------------------------------------
    Name        : gokTouchPerFrame
    Description : Called every frame from rndFlush (game thread): delayed
                  releases, long-press detection, double-tap selection and the
                  HUD snapshot.
-----------------------------------------------------------------------------*/
void gokTouchPerFrame(void)
{
    if (gokLmbUpFrames > 0 && --gokLmbUpFrames == 0)
    {
        keyPressUp(LMOUSE_BUTTON);
    }
    if (gokModUpFrames > 0 && --gokModUpFrames == 0)
    {
        gokReleaseModifiers();
    }
    /* Selection changes and menus are run from event processing (like the
       keyboard paths), not from inside the render flush. */
    if (gokSelectTypeFrames > 0 && --gokSelectTypeFrames == 0)
    {
        gokPushUserEvent(GOK_UEV_SELECT_TYPE, 0);
    }

    if (gokTouchCount == 1 && !gokMoved && !gokLongFired && !gokMultiFinger
        && !gokBand && !gokMenuPointer && !mouseDisabled && GOK_IN_GAMEPLAY()
        && piePointSpecMode == PSM_Idle
        && (SDL_GetTicks() - gokDownMs) >= GOK_LONGPRESS_MS)
    {                                       /* long-press: context menu */
        gokLongFired = TRUE;
        gokTapCount = 0;
        gokPushUserEvent(GOK_UEV_LONG_PRESS, 0);
    }

    if (++gokHudFrame >= 4)
    {
        gokHudFrame = 0;
        gokHudBuild();
    }
    gokUiPerFrame();
}

/*-----------------------------------------------------------------------------
    Work queued from the UI thread, run on the game thread by HandleEvent.
-----------------------------------------------------------------------------*/

bool32 gokHandleUserEvent(const SDL_UserEvent *ue)
{
    switch (ue->code)
    {
        case GOK_UEV_UI:
            gokUiDrainActions();
            return TRUE;
        case GOK_UEV_MOVE_SHIPS:
            if (!GOK_IN_GAMEPLAY()) return TRUE;
            if (piePointSpecMode != PSM_Idle)
            {                               /* MOVE again while the disk is up: cancel it */
                piePointModeOnOff();
                return TRUE;
            }
            mrHoldLeft  = mrNULL;           /* mrMoveShips bails while a hold is active */
            mrHoldRight = mrNULL;
            mrMoveShips(NULL, NULL);
            return TRUE;
        case GOK_UEV_LONG_PRESS:
            if (GOK_IN_GAMEPLAY() && piePointSpecMode == PSM_Idle && !mouseDisabled)
            {
                mrRightClickMenu();
            }
            return TRUE;
        case GOK_UEV_SELECT_TYPE:
            if (GOK_IN_GAMEPLAY())
            {
                gokSelectSameTypeOnScreen();
            }
            return TRUE;
        case GOK_UEV_SHOW_CURSOR:
            mouseCursorShow();
            mouseClipToRect(NULL);
            return TRUE;
        case GOK_UEV_MOVE_CONFIRM:
            if (GOK_IN_GAMEPLAY() && piePointSpecMode != PSM_Idle)
            {                               /* click at the aimed point issues the move */
                keyPressDown(LMOUSE_BUTTON);
                gokLmbUpFrames = 2;
            }
            return TRUE;
        case GOK_UEV_MOVE_CANCEL:
            if (piePointSpecMode != PSM_Idle)
            {
                piePointModeOnOff();
                soundEvent(NULL, UI_ClickCancel);
            }
            return TRUE;
        case GOK_UEV_ALTITUDE:
            if (piePointSpecMode == PSM_XY)
            {                               /* height above the disk, kept by the XY update */
                real32 alt = (real32)(intptr_t)ue->data1 / 1000.0f * (pieMaxMoveVertical * 0.5f);
                piePointSpecZ = alt;
                pieHeightPoint.x = piePlanePoint.x;
                pieHeightPoint.y = piePlanePoint.y;
                pieHeightPoint.z = piePlanePoint.z + alt;
            }
            return TRUE;
        case GOK_UEV_LMB:
            if (ue->data1 != NULL)
            {                               /* press at the cursor (hold + drag = band) */
                if (!GOK_IN_GAMEPLAY() || gokLmbHeld || gokBand) return TRUE;
                gokLmbUpFrames = 0;
                gokHoldModifiers(FALSE);
                mouseLClick();
                keyPressDown(LMOUSE_BUTTON);
                gokLmbHeld = TRUE;
            }
            else if (gokLmbHeld)
            {                               /* release a frame or two later, never same-frame */
                gokLmbHeld = FALSE;
                gokLmbUpFrames = 2;
                gokModUpFrames = 4;
            }
            return TRUE;
        case GOK_UEV_RMB_MENU:
            if (GOK_IN_GAMEPLAY() && piePointSpecMode == PSM_Idle && !mouseDisabled)
            {
                mrRightClickMenu();
            }
            return TRUE;
        case GOK_UEV_COMMAND:
            if (!GOK_IN_GAMEPLAY() || piePointSpecMode != PSM_Idle) return TRUE;
            mrHoldLeft  = mrNULL;
            mrHoldRight = mrNULL;
            switch ((int)(intptr_t)ue->data1)
            {
                case DELTA_FORMATION:   mrDeltaFormation(NULL, NULL);  break;
                case BROAD_FORMATION:   mrBroadFormation(NULL, NULL);  break;
                case DELTA3D_FORMATION: mrXFormation(NULL, NULL);      break;
                case CLAW_FORMATION:    mrClawFormation(NULL, NULL);   break;
                case WALL_FORMATION:    mrWallFormation(NULL, NULL);   break;
                case SPHERE_FORMATION:  mrSphereFormation(NULL, NULL); break;
                case CUSTOM_FORMATION:  mrCustomFormation(NULL, NULL); break;
                case GOK_CMD_HARVEST:   mrHarvestResources(NULL, NULL); break;
                case GOK_CMD_RETIRE:    mrRetire(NULL, NULL);          break;
                case GOK_CMD_SCUTTLE:   mrScuttle(NULL, NULL);         break;
                case GOK_CMD_DOCK:      mrDockingOrders(NULL, NULL);   break;
                case GOK_CMD_STOP:      mrCancel(NULL, NULL);          break;
                case GOK_CMD_LAUNCH:    mrLaunch(NULL, NULL);          break;
                default: break;
            }
            return TRUE;
        default:
            return FALSE;
    }
}

/*-----------------------------------------------------------------------------
    JNI entry points (org.homeworld.gok.HomeworldActivity), UI thread.
-----------------------------------------------------------------------------*/
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeInjectSDLKey(
    JNIEnv *env, jobject obj, jint sdlKey, jboolean down)
{
    SDL_Event ev;
    (void)env; (void)obj;
    SDL_zero(ev);
    ev.type                = down ? SDL_KEYDOWN : SDL_KEYUP;
    ev.key.state           = down ? SDL_PRESSED : SDL_RELEASED;
    ev.key.keysym.sym      = (SDL_Keycode)sdlKey;
    ev.key.keysym.scancode = SDL_GetScancodeFromKey((SDL_Keycode)sdlKey);
    SDL_PushEvent(&ev);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeInjectSDLMouseButton(
    JNIEnv *env, jobject obj, jint sdlBtn, jboolean down)
{
    SDL_Event ev;
    int x = 0, y = 0;
    (void)env; (void)obj;
    SDL_GetMouseState(&x, &y);
    SDL_zero(ev);
    ev.type          = down ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP;
    ev.button.state  = down ? SDL_PRESSED : SDL_RELEASED;
    ev.button.button = (Uint8)sdlBtn;
    ev.button.clicks = 1;
    ev.button.x      = x;
    ev.button.y      = y;
    SDL_PushEvent(&ev);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeMoveShips(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokPushUserEvent(GOK_UEV_MOVE_SHIPS, 0);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeMoveConfirm(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokPushUserEvent(GOK_UEV_MOVE_CONFIRM, 0);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeMoveCancel(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokPushUserEvent(GOK_UEV_MOVE_CANCEL, 0);
}

/* altitude in -1..1 of the allowed vertical range */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetMoveAltitude(
    JNIEnv *env, jobject obj, jfloat frac)
{
    (void)env; (void)obj;
    if (frac < -1.0f) frac = -1.0f;
    if (frac >  1.0f) frac =  1.0f;
    gokPushUserEvent(GOK_UEV_ALTITUDE, (intptr_t)(frac * 1000.0f));
}

/* HUD order, see GOK_CMD_*; runs on the game thread */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeCommand(
    JNIEnv *env, jobject obj, jint cmd)
{
    (void)env; (void)obj;
    if ((cmd >= 0 && cmd <= GOK_CMD_FORMATION_LAST) || (cmd >= GOK_CMD_HARVEST && cmd <= GOK_CMD_LAUNCH))
        gokPushUserEvent(GOK_UEV_COMMAND, (intptr_t)cmd);
}

/* Cursor-only mode on/off */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetCursorOnly(
    JNIEnv *env, jobject obj, jboolean on)
{
    (void)env; (void)obj;
    gokCursorOnly = on ? 1 : 0;
}

/* Click buttons of cursor mode: btn 1 = left (press/release), 3 = right */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeCursorButton(
    JNIEnv *env, jobject obj, jint btn, jboolean down)
{
    (void)env; (void)obj;
    if (btn == 1) gokPushUserEvent(GOK_UEV_LMB, down ? 1 : 0);
    else if (btn == 3 && down) gokPushUserEvent(GOK_UEV_RMB_MENU, 0);
}

/* 0 = normal, 1 = attack (ATK armed), 2 = guard (GRD armed) */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetTapMode(
    JNIEnv *env, jobject obj, jint mode)
{
    (void)env; (void)obj;
    gokTapMode = (mode == GOK_TAP_ATTACK || mode == GOK_TAP_GUARD) ? mode : GOK_TAP_NORMAL;
}

JNIEXPORT jboolean JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeIsInMenu(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    return GOK_IN_GAMEPLAY() ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeGetHudState(JNIEnv *env, jobject obj)
{
    char copy[sizeof(gokHudText)];
    (void)obj;
    if (gokHudLock != NULL && SDL_LockMutex(gokHudLock) == 0)
    {
        memcpy(copy, gokHudText, sizeof(copy));
        SDL_UnlockMutex(gokHudLock);
    }
    else
    {
        strcpy(copy, "1|0|0|0|0|0|0|-1|-1|");
    }
    copy[sizeof(copy) - 1] = '\0';
    return (*env)->NewStringUTF(env, copy);
}

#endif /* __ANDROID__ */
