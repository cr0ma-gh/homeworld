/*=============================================================================
    gok_ui.c: bridge between the in-game managers and the native Android UI.
    See gok_ui.h.
=============================================================================*/
#ifdef __ANDROID__

#include <jni.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <SDL2/SDL.h>

#include "ConsMgr.h"
#include "FEFlow.h"
#include "LaunchMgr.h"
#include "ResearchGUI.h"
#include "Globals.h"
#include "avi.h"
extern char psDirectory[80];             /* PlugScreen.c: non-empty while a plug screen (Sierra intro, credits) shows */
#include "Types.h"
#include "glinc.h"
#include "prim2d.h"
#include "Region.h"
#include "gok_ui.h"

extern bool32 feUiLegacyScreen(fescreen *screen);     /* FEFlow.c */
extern regionhandle feUiRegionById(int id);

int gokUiFeNative = 0;

/*-----------------------------------------------------------------------------
    Text capture: the native menus show what the engine's own draw code prints
-----------------------------------------------------------------------------*/
static char *gokCapBuf = NULL;
static int   gokCapSize = 0, gokCapLen = 0;

void gokUiCaptureBegin(char *buf, int size)
{
    gokCapBuf = buf;
    gokCapSize = size;
    gokCapLen = 0;
    if (size > 0) buf[0] = '\0';
}

void gokUiCaptureEnd(void)
{
    gokCapBuf = NULL;
}

void gokUiFontText(int x, const char *str, int n)
{
    int k = 0, room;
    (void)x;
    if (gokCapBuf == NULL || str == NULL) return;
    room = gokCapSize - gokCapLen - 1;
    if (room <= 1) return;
    if (gokCapLen > 0)
    {                                       /* separate pieces (columns) with a tab */
        gokCapBuf[gokCapLen++] = '\t';
        room--;
    }
    while (str[k] && k < n && k < room)
    {
        gokCapBuf[gokCapLen + k] = str[k];
        k++;
    }
    gokCapLen += k;
    gokCapBuf[gokCapLen] = '\0';
}

#define GOK_REGCAP 48
#define GOK_REGLEN 160
static struct { void *reg; char text[GOK_REGLEN]; } gokRegCap[GOK_REGCAP];
static int   gokRegNext = 0;
static void *gokRegCur = NULL;
static char  gokRegTmp[GOK_REGLEN];

void gokUiRegionDrawBegin(void *region)
{
    if (!gokUiFeNative || gokCapBuf != NULL) return;
    gokRegCur = region;
    gokUiCaptureBegin(gokRegTmp, sizeof(gokRegTmp));
}

void gokUiRegionDrawEnd(void)
{
    int i, slot = -1;
    if (gokRegCur == NULL) return;
    gokUiCaptureEnd();
    for (i = 0; i < GOK_REGCAP; i++)
    {
        if (gokRegCap[i].reg == gokRegCur) { slot = i; break; }
    }
    if (slot < 0)
    {
        slot = gokRegNext;
        gokRegNext = (gokRegNext + 1) % GOK_REGCAP;
        gokRegCap[slot].reg = gokRegCur;
    }
    memcpy(gokRegCap[slot].text, gokRegTmp, sizeof(gokRegTmp));
    gokRegCur = NULL;
}

const char *gokUiRegionText(void *region)
{
    int i;
    for (i = 0; i < GOK_REGCAP; i++)
    {
        if (gokRegCap[i].reg == region) return gokRegCap[i].text;
    }
    return "";
}

/*-----------------------------------------------------------------------------
    Engine-drawn views shown inside the native menus (colour pickers,
    previews...): the region is drawn again, scaled into the native box.
-----------------------------------------------------------------------------*/
#define GOK_MIRRORS 8
static struct { int id; float x0, y0, x1, y1; } gokMirror[GOK_MIRRORS];
static int gokMirrorN = 0;

static void gokUiMirrorSet(int id, float x0, float y0, float x1, float y1)
{
    int i;
    for (i = 0; i < gokMirrorN; i++)
    {
        if (gokMirror[i].id == id) break;
    }
    if (x1 <= x0 || y1 <= y0)
    {                                       /* remove */
        if (i < gokMirrorN)
        {
            gokMirror[i] = gokMirror[gokMirrorN - 1];
            gokMirrorN--;
        }
        return;
    }
    if (i == gokMirrorN)
    {
        if (gokMirrorN >= GOK_MIRRORS) return;
        gokMirrorN++;
    }
    gokMirror[i].id = id;
    gokMirror[i].x0 = x0; gokMirror[i].y0 = y0;
    gokMirror[i].x1 = x1; gokMirror[i].y1 = y1;
}

static void gokUiMirrorsDraw(void)
{
    GLint vp[4];
    int i;
    sdword wasPrim = primModeEnabled;
    if (gokMirrorN == 0) return;
    glGetIntegerv(GL_VIEWPORT, vp);
    for (i = 0; i < gokMirrorN; i++)
    {
        regionhandle reg = feUiRegionById(gokMirror[i].id);
        float W = (float)MAIN_WindowWidth, H = (float)MAIN_WindowHeight;
        float hx0, hy0, hx1, hy1, rw, rh, k, ox, oy;
        if (reg == NULL || reg->drawFunction == NULL) continue;
        rw = (float)(reg->rect.x1 - reg->rect.x0);
        rh = (float)(reg->rect.y1 - reg->rect.y0);
        if (rw < 2 || rh < 2) continue;
        hx0 = gokMirror[i].x0 * vp[2]; hx1 = gokMirror[i].x1 * vp[2];
        hy0 = gokMirror[i].y0 * vp[3]; hy1 = gokMirror[i].y1 * vp[3];
        k = (hx1 - hx0) / rw;
        if ((hy1 - hy0) / rh < k) k = (hy1 - hy0) / rh;
        if (k > 8.0f) k = 8.0f;
        ox = hx0 + ((hx1 - hx0) - rw * k) * 0.5f - reg->rect.x0 * k;
        oy = hy0 + ((hy1 - hy0) - rh * k) * 0.5f - reg->rect.y0 * k;
        glEnable(GL_SCISSOR_TEST);
        glScissor(vp[0] + (GLint)hx0, vp[1] + vp[3] - (GLint)hy1, (GLsizei)(hx1 - hx0), (GLsizei)(hy1 - hy0));
        glClearColor(0.016f, 0.047f, 0.063f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        glViewport(vp[0] + (GLint)ox, vp[1] + vp[3] - (GLint)(oy + H * k), (GLsizei)(W * k), (GLsizei)(H * k));
        primModeSet2();
        reg->drawFunction(reg);
        glViewport(vp[0], vp[1], vp[2], vp[3]);
        glDisable(GL_SCISSOR_TEST);
    }
    if (!wasPrim) primModeClear2();
}

/*-----------------------------------------------------------------------------
    JSON helpers
-----------------------------------------------------------------------------*/
static void gjReserve(GokJson *j, int extra)
{
    if (j->len + extra + 1 <= j->cap) return;
    {
        int cap = j->cap ? j->cap : 4096;
        char *nb;
        while (cap < j->len + extra + 1) cap *= 2;
        nb = (char *)realloc(j->buf, (size_t)cap);
        if (nb == NULL) return;
        j->buf = nb;
        j->cap = cap;
    }
}

void gjf(GokJson *j, const char *fmt, ...)
{
    va_list ap;
    int n;
    char tmp[512];
    va_start(ap, fmt);
    n = vsnprintf(tmp, sizeof(tmp), fmt, ap);
    va_end(ap);
    if (n < 0) return;
    if (n >= (int)sizeof(tmp)) n = (int)sizeof(tmp) - 1;
    gjReserve(j, n);
    if (j->len + n + 1 > j->cap) return;
    memcpy(j->buf + j->len, tmp, (size_t)n);
    j->len += n;
    j->buf[j->len] = '\0';
}

void gjs(GokJson *j, const char *src)
{
    const unsigned char *s = (const unsigned char *)(src ? src : "");
    gjReserve(j, (int)strlen((const char *)s) * 6 + 2);
    if (j->buf == NULL || j->len + 2 > j->cap) return;
    j->buf[j->len++] = '"';
    for (; *s; s++)
    {
        unsigned char c = *s;
        if (j->len + 8 > j->cap) gjReserve(j, 64);
        if (j->len + 8 > j->cap) break;
        if (c == '"' || c == '\\')
        {
            j->buf[j->len++] = '\\';
            j->buf[j->len++] = (char)c;
        }
        else if (c == '\n')
        {
            j->buf[j->len++] = '\\';
            j->buf[j->len++] = 'n';
        }
        else if (c < 0x20)
        {
            j->buf[j->len++] = ' ';
        }
        else if (c < 0x80)
        {
            j->buf[j->len++] = (char)c;
        }
        else
        {                                   /* Latin-1 -> UTF-8 */
            j->buf[j->len++] = (char)(0xC0 | (c >> 6));
            j->buf[j->len++] = (char)(0x80 | (c & 0x3F));
        }
    }
    j->buf[j->len++] = '"';
    j->buf[j->len] = '\0';
}

/*-----------------------------------------------------------------------------
    Snapshot (game thread writes, UI thread reads)
-----------------------------------------------------------------------------*/
static SDL_mutex *gokUiLock = NULL;
static char      *gokUiText = NULL;
static int        gokUiFrame = 0;
static GokJson    gokUiJson = { NULL, 0, 0 };

static void gokUiPublish(const char *text)
{
    char *copy = strdup(text);
    if (copy == NULL) return;
    if (gokUiLock == NULL) gokUiLock = SDL_CreateMutex();
    if (gokUiLock != NULL && SDL_LockMutex(gokUiLock) == 0)
    {
        free(gokUiText);
        gokUiText = copy;
        SDL_UnlockMutex(gokUiLock);
    }
    else
    {
        free(copy);
    }
}

/* hide every native panel now (before a blocking movie, for instance) */
void gokUiForceNone(void)
{
    gokUiPublish("{\"screen\":\"none\"}");
}

static bool32 gokUiHole = FALSE;      /* the native panel shows a 3D preview hole */

void gokUiPerFrame(void)
{
    GokJson *j = &gokUiJson;
    /* the tutorial points at the original screens' buttons: keep them */
    bool32 any = (cmActive || rmGUIActive || lmActive) && tutorial != TUTORIAL_ONLY;
    extern bool32 svUiOverride;
    bool32 fe;
    /* the 3D preview moves into the native panel's hole (build / launch) */
    svUiOverride = gokUiHole && (cmActive || lmActive) && tutorial != TUTORIAL_ONLY;
    {
        extern void svUiRenderLate(void);
        svUiRenderLate();                   /* 3D preview deferred by svShipViewRender this frame */
    }
    fe  = !any && !aviIsPlaying && psDirectory[0] == 0 && feStackIndex > 0 && feStack[feStackIndex].screen != NULL
          && !feUiLegacyScreen(feStack[feStackIndex].screen);
    gokUiFeNative = fe;
    if (fe) gokUiMirrorsDraw();
    else gokMirrorN = 0;

    /* refresh often while something is on screen, rarely otherwise */
    if (++gokUiFrame < ((any || fe) ? 3 : 15)) return;
    gokUiFrame = 0;

    j->len = 0;
    gjReserve(j, 64);
    if (j->buf == NULL) return;
    j->buf[0] = '\0';

    if (fe)
    {
        gjf(j, "{\"screen\":\"fe\",");
        feUiWrite(j);
        gjf(j, "}");
    }
    else if (!any)
    {
        gjf(j, "{\"screen\":\"none\"}");
    }
    else if (cmActive)
    {
        gjf(j, "{\"screen\":\"build\",");
        cmUiWrite(j);
        gjf(j, "}");
    }
    else if (rmGUIActive)
    {
        gjf(j, "{\"screen\":\"research\",");
        rmUiWrite(j);
        gjf(j, "}");
    }
    else if (lmActive)
    {
        gjf(j, "{\"screen\":\"launch\",");
        lmUiWrite(j);
        gjf(j, "}");
    }
    else
    {
        gjf(j, "{\"screen\":\"none\"}");
    }
    gokUiPublish(j->buf);
}

/*-----------------------------------------------------------------------------
    Actions (UI thread enqueues, game thread runs)
-----------------------------------------------------------------------------*/
#define GOK_UI_QUEUE 48
#define GOK_UI_ACTLEN 192

static char gokUiQueue[GOK_UI_QUEUE][GOK_UI_ACTLEN];
static int  gokUiHead = 0, gokUiTail = 0;

static void gokUiRun(const char *action)
{
    char verb[32] = "";
    int a = 0, b = 0;
    if (sscanf(action, "%31s %d %d", verb, &a, &b) < 1) return;

    if (strcmp(verb, "sv.rect") == 0)
    {                                       /* 3D preview hole, in 1/10000 of the screen */
        extern rectangle svUiRect;
        int c = 0, d = 0;
        if (sscanf(action, "%*s %d %d %d %d", &a, &b, &c, &d) == 4)
        {
            svUiRect.x0 = (sdword)((long)a * MAIN_WindowWidth / 10000);
            svUiRect.y0 = (sdword)((long)b * MAIN_WindowHeight / 10000);
            svUiRect.x1 = (sdword)((long)c * MAIN_WindowWidth / 10000);
            svUiRect.y1 = (sdword)((long)d * MAIN_WindowHeight / 10000);
            gokUiHole = (c > a && d > b);
        }
        else gokUiHole = FALSE;
        return;
    }

    if (strncmp(verb, "fe.", 3) == 0)
    {
        int at = 0;
        if (!gokUiFeNative) return;
        if (strcmp(verb, "fe.mirror") == 0)
        {                                   /* id x0 y0 x1 y1, 1/10000 of the screen */
            int c = 0, d = 0, e = 0, f = 0;
            if (sscanf(action, "%*s %d %d %d %d %d", &a, &c, &d, &e, &f) == 5)
                gokUiMirrorSet(a, c / 10000.0f, d / 10000.0f, e / 10000.0f, f / 10000.0f);
            return;
        }
        if (strcmp(verb, "fe.mirrors") == 0) { gokMirrorN = 0; return; }
        if (strcmp(verb, "fe.color") == 0)
        {                                   /* stripe(0/1) rgb: native colour picker */
            extern void cpUiSet(int stripe, int rgb);
            if (sscanf(action, "%*s %d %d", &a, &b) == 2) cpUiSet(a, b);
            gokUiFrame = 1000;
            return;
        }
        if (strcmp(verb, "fe.mouse") == 0)
        {                                   /* id action fx fy, 1/10000 of the region */
            int c = 0, d = 0;
            regionhandle reg;
            if (sscanf(action, "%*s %d %d %d %d", &a, &b, &c, &d) != 4) return;
            reg = feUiRegionById(a);
            if (reg == NULL) return;
            gokUiMouse(b, reg->rect.x0 + (int)((long)c * (reg->rect.x1 - reg->rect.x0) / 10000),
                          reg->rect.y0 + (int)((long)d * (reg->rect.y1 - reg->rect.y0) / 10000));
            return;
        }
        /* fe.<verb> id [b] [rest...] */
        if (sscanf(action, "%*s %d %n", &a, &at) < 1 || at <= 0) return;
        b = atoi(action + at);
        if (strcmp(verb, "fe.text") == 0) feUiAction(verb + 3, a, 0, action + at);
        else
        {
            const char *rest = strchr(action + at, ' ');
            feUiAction(verb + 3, a, b, rest ? rest + 1 : "");
        }
        gokUiFrame = 1000;
        return;
    }
    else if (strncmp(verb, "cm.", 3) == 0)
    {
        if (cmActive) cmUiAction(verb + 3, a, b);
    }
    else if (strncmp(verb, "rm.", 3) == 0)
    {
        if (rmGUIActive) rmUiAction(verb + 3, a, b);
    }
    else if (strncmp(verb, "lm.", 3) == 0)
    {
        if (lmActive) lmUiAction(verb + 3, a, b);
    }
    gokUiFrame = 1000;                      /* republish on the next frame */
}

void gokUiDrainActions(void)
{
    char action[GOK_UI_ACTLEN];
    for (;;)
    {
        bool32 got = FALSE;
        if (gokUiLock == NULL) return;
        if (SDL_LockMutex(gokUiLock) == 0)
        {
            if (gokUiTail != gokUiHead)
            {
                memcpy(action, gokUiQueue[gokUiTail], sizeof(action));
                gokUiTail = (gokUiTail + 1) % GOK_UI_QUEUE;
                got = TRUE;
            }
            SDL_UnlockMutex(gokUiLock);
        }
        if (!got) return;
        gokUiRun(action);
    }
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeUiAction(JNIEnv *env, jobject obj, jstring jaction)
{
    const char *s;
    SDL_Event ev;
    (void)obj;
    if (jaction == NULL) return;
    s = (*env)->GetStringUTFChars(env, jaction, NULL);
    if (s == NULL) return;
    if (gokUiLock == NULL) gokUiLock = SDL_CreateMutex();
    if (gokUiLock != NULL && SDL_LockMutex(gokUiLock) == 0)
    {
        int next = (gokUiHead + 1) % GOK_UI_QUEUE;
        if (next != gokUiTail)
        {
            strncpy(gokUiQueue[gokUiHead], s, GOK_UI_ACTLEN - 1);
            gokUiQueue[gokUiHead][GOK_UI_ACTLEN - 1] = '\0';
            gokUiHead = next;
        }
        SDL_UnlockMutex(gokUiLock);
    }
    (*env)->ReleaseStringUTFChars(env, jaction, s);

    SDL_zero(ev);
    ev.type      = SDL_USEREVENT;
    ev.user.code = GOK_UEV_UI;
    SDL_PushEvent(&ev);
}

JNIEXPORT jstring JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeUiState(JNIEnv *env, jobject obj)
{
    jstring out = NULL;
    (void)obj;
    if (gokUiLock != NULL && SDL_LockMutex(gokUiLock) == 0)
    {
        if (gokUiText != NULL) out = (*env)->NewStringUTF(env, gokUiText);
        SDL_UnlockMutex(gokUiLock);
    }
    if (out == NULL) out = (*env)->NewStringUTF(env, "{\"screen\":\"none\"}");
    return out;
}

/* colour picker: the game's own colourized ship picture, ARGB */
JNIEXPORT jintArray JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeCpPreview(JNIEnv *env, jobject obj)
{
    extern int cpUiPreviewPixels(int *out, int max);
    static int buf[256 * 128];
    jintArray arr;
    int n;
    (void)obj;
    n = cpUiPreviewPixels(buf, 256 * 128);
    if (n <= 0) return NULL;
    arr = (*env)->NewIntArray(env, n);
    if (arr != NULL) (*env)->SetIntArrayRegion(env, arr, 0, n, (const jint *)buf);
    return arr;
}

#endif /* __ANDROID__ */

/* ------------------------------------------------------------------------ */
/*  Front-end backdrop: the game's own mission-1 background (BTG) behind    */
/*  the native menus, slowly panning. Loaded from the installed data.       */
/* ------------------------------------------------------------------------ */
#include <math.h>
#include "BTG.h"
#include "Camera.h"
#include "FastMath.h"
#include "File.h"
#include "Memory.h"
#include "rglu.h"
#include "main.h"

#include "Universe.h"
#include "ObjTypes.h"
#include "Light.h"
#include "Mesh.h"
#include "render.h"

extern void InitStatDerelictInfo(DerelictStaticInfo *derelictStatInfo, DerelictType derelicttype);
static float gokFeWorldRadius = 0.0f;            /* model units, before scaleFactor */
static float gokFeWorldC[3] = { 0, 0, 1 };       /* where the (partial) model's surface is */
static sdword gokFeWorldScheme = 0;

/* Kharak: the game's own planet model (derelict PlanetOfOrigin), loaded from
   the installed data. Level loads free it again; it is reloaded here. */
static meshdata *gokFeWorldMesh(DerelictStaticInfo **out)
{
    DerelictStaticInfo *si = &derelictStaticInfos[PlanetOfOrigin];
    meshdata *mesh;
    static int settle = 0, failed = 0;
    if (!bitTest(si->staticheader.infoFlags, IF_InfoLoaded) || si->staticheader.LOD == NULL)
    {
        /* not during start-up: wait until the menus have been up a while */
        if (failed || ++settle < 45) return NULL;
        settle = 0;
        if (!fileExists("Derelicts/PlanetOfOrigin.shp", 0)) { failed = 1; return NULL; }
        InitStatDerelictInfo(si, PlanetOfOrigin);
        if (si->staticheader.LOD == NULL) { failed = 1; return NULL; }
        bitSet(si->staticheader.infoFlags, IF_InfoLoaded);
        {
            /* upload its textures; the loading-screen bars stay quiet */
            extern void trRegistryRefresh(void);
            extern int gokHorseRaceMute;
            extern bool32 hrAbortLoadingGame;
            bool32 abortWas = hrAbortLoadingGame;
            hrAbortLoadingGame = FALSE;
            gokHorseRaceMute = 1;
            trRegistryRefresh();
            gokHorseRaceMute = 0;
            hrAbortLoadingGame = abortWas;
        }
        gokFeWorldRadius = 0.0f;
    }
    mesh = (meshdata *)si->staticheader.LOD->level[0].pData;
    if (mesh == NULL || mesh->nPolygonObjects < 1) return NULL;
    if (gokFeWorldRadius <= 0.0f)
    {
        polygonobject *o = &mesh->object[0];
        sdword v;
        double cx = 0, cy = 0, cz = 0, cl;
        for (v = 0; v < o->nVertices; v++)
        {
            vertexentry *e = &o->pVertexList[v];
            float r = (float)sqrt(e->x * e->x + e->y * e->y + e->z * e->z);
            if (r > gokFeWorldRadius) gokFeWorldRadius = r;
            cx += e->x; cy += e->y; cz += e->z;
        }
        if (gokFeWorldRadius <= 0.0f) gokFeWorldRadius = 1.0f;
        cl = sqrt(cx * cx + cy * cy + cz * cz);
        if (cl > 1e-6)
        {
            gokFeWorldC[0] = (float)(cx / cl); gokFeWorldC[1] = (float)(cy / cl); gokFeWorldC[2] = (float)(cz / cl);
        }
        /* the colour scheme its textures were registered for (UnivUpdate.c) */
        gokFeWorldScheme = 0;
        for (v = 0; v < MAX_MULTIPLAYER_PLAYERS; v++)
        {
            if (si->teamColor[v]) { gokFeWorldScheme = v; break; }
        }
    }
    *out = si;
    return mesh;
}

static int gokFeBgLoaded = 0;
static float gokFeBgYaw = 0.0f, gokFeBgPitch = -0.08f;   /* where the planet is */
static bool32 gokFeBgWasGame = FALSE;

static void gokFeBackdropLoad(void)
{
    /* the tutorial's background has Kharak in it; mission 1 as a fallback */
    static const char *missions[2] = { "Tutorials/Tutorial1/Tutorial1.mission",
                                       "SinglePlayer/Mission01/Mission01.mission" };
    const char *mission = missions[fileExists((char *)missions[0], 0) ? 0 : 1];
    char dir[96];
    char name[64] = "default";
    char full[160];
    float theta = 0.0f, phi = 0.0f;
    char *data = NULL;
    sdword len = 0;

    if (fileExists((char *)mission, 0))
    {
        len = fileLoadAlloc((char *)mission, (void **)&data, 0);
    }
    if (data != NULL && len > 0)
    {
        char *text = memAlloc(len + 1, "gokFeBg", 0);
        char *line;
        memcpy(text, data, len);
        text[len] = 0;
        memFree(data);
        for (line = text; line != NULL && *line; )
        {
            char *next = strpbrk(line, "\r\n");
            if (next) *next++ = 0;
            while (*line == ' ' || *line == '\t') line++;
            if (strncasecmp(line, "Background", 10) == 0)
            {
                char *c;
                for (c = line + 10; *c; c++) if (*c == ',') *c = ' ';
                sscanf(line + 10, "%63s %f %f", name, &theta, &phi);
                break;
            }
            while (next && (*next == '\r' || *next == '\n')) next++;
            line = next;
        }
        memFree(text);
    }
    btgSetTheta(theta);
    btgSetPhi(phi);
    strncpy(dir, mission, sizeof(dir) - 1);
    dir[sizeof(dir) - 1] = 0;
    if (strrchr(dir, '/')) strrchr(dir, '/')[1] = 0;
    snprintf(full, sizeof(full), "%s%s%s", dir, name, strchr(name, '.') ? "" : ".btg");
    if (!fileExists(full, 0))
    {
        snprintf(full, sizeof(full), "BTG/%s%s", name, strchr(name, '.') ? "" : ".btg");
    }
    if (!fileExists(full, 0))
    {
        strcpy(full, "BTG/default.btg");
    }
    btgLoad(full);
    {
        extern bool32 btgBrightestDirection(vector *out);
        extern bool32 btgLargestStarDirection(vector *out);
        vector d;
        if (btgLargestStarDirection(&d) || btgBrightestDirection(&d))
        {
            gokFeBgYaw = (float)atan2(d.y, d.x);
            gokFeBgPitch = (float)asin(d.z < -1 ? -1 : d.z > 1 ? 1 : d.z);
        }
    }
}

/* Called before the (hidden) engine menus are drawn: returns TRUE when the
   native menus are up and the engine's own menu drawing should be masked. */
bool32 gokFeBackdropRender(void)
{
    float t, a, w, h;
    if (gameIsRunning)
    {
        gokFeBgWasGame = TRUE;
        return FALSE;
    }
    if (!gokUiFeNative) return FALSE;
    if (!gokFeBgLoaded || gokFeBgWasGame)        /* a mission leaves its own background loaded */
    {
        gokFeBackdropLoad();
        gokFeBgLoaded = 1;
        gokFeBgWasGame = FALSE;
    }
    w = (float)MAIN_WindowWidth;
    h = (float)MAIN_WindowHeight;
    t = (float)SDL_GetTicks() / 1000.0f;
    /* the planet on the left third of the screen, the view drifting slowly
       around it; screen-left is the camera's +yaw side (z up) */
    {
        float hfov = 2.0f * (float)atan(tan(DEG_TO_RAD(btgFieldOfView) * 0.5f) * w / (h > 0 ? h : 1));
        a = gokFeBgYaw - hfov * 0.22f + 0.06f * (float)sin(t * 0.05f);
    }

    glMatrixMode(GL_PROJECTION);
    glPushMatrix();
    glLoadIdentity();
    rgluPerspective(btgFieldOfView, w / (h > 0 ? h : 1), 100.0f, CAMERA_CLIP_FAR + 1000.0f);
    glMatrixMode(GL_MODELVIEW);
    glPushMatrix();
    glLoadIdentity();
    {
        float pitch = gokFeBgPitch * 0.85f + 0.02f * (float)sin(t * 0.037f);
        rgluLookAt(0.0f, 0.0f, 0.0f, (float)(cos(a) * cos(pitch)), (float)(sin(a) * cos(pitch)), (float)sin(pitch),
                   0.0f, 0.0f, 1.0f);
    }
    btgRender();
    {
        /* Kharak on the left third of the screen, turning slowly */
        DerelictStaticInfo *si = NULL;
        meshdata *mesh = gokFeWorldMesh(&si);
        if (mesh != NULL)
        {
            /* eye space: the planet's centre in the bottom-left corner, its
               surface turned toward the camera and the upper right, so the
               open side of the (partial) model stays off screen */
            float vfov = DEG_TO_RAD(btgFieldOfView);
            float aspect = w / (h > 0 ? h : 1);
            float ty = (float)tan(vfov * 0.5f), tx = ty * aspect;
            float dist = 10000.0f;
            float radius = dist * ty * 1.05f;
            float scale = radius / gokFeWorldRadius;
            float u[3] = { 0.42f, 0.42f, 1.0f }, ul, c[3], axis[3], dot, ang;
            GLfloat lpos[4] = { 0.65f, 0.55f, 0.55f, 0.0f };
            ul = (float)sqrt(u[0] * u[0] + u[1] * u[1] + u[2] * u[2]);
            u[0] /= ul; u[1] /= ul; u[2] /= ul;
            c[0] = gokFeWorldC[0]; c[1] = gokFeWorldC[1]; c[2] = gokFeWorldC[2];
            axis[0] = c[1] * u[2] - c[2] * u[1];
            axis[1] = c[2] * u[0] - c[0] * u[2];
            axis[2] = c[0] * u[1] - c[1] * u[0];
            dot = c[0] * u[0] + c[1] * u[1] + c[2] * u[2];
            ang = (float)(acos(dot < -1 ? -1 : dot > 1 ? 1 : dot) * 180.0 / M_PI);
            if (axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2] < 1e-8f) { axis[0] = 1; axis[1] = 0; axis[2] = 0; }

            glMatrixMode(GL_PROJECTION);
            glLoadIdentity();
            rgluPerspective(btgFieldOfView, w / (h > 0 ? h : 1), dist * 0.01f, dist * 4.0f);
            glMatrixMode(GL_MODELVIEW);
            {
                /* light from the right, given in eye space */
                extern lightinfo lightDefaultLight;
                real32 keep[4];
                memcpy(keep, lightDefaultLight.position, sizeof(keep));
                lightDefaultLightSet();
                memcpy(lightDefaultLight.position, lpos, sizeof(keep));
                glPushMatrix();
                glLoadIdentity();
                lightPositionSet();
                glPopMatrix();
                memcpy(lightDefaultLight.position, keep, sizeof(keep));
            }
            {
                GLfloat dif[4] = { 1.15f, 1.08f, 1.0f, 1.0f }, amb[4] = { 0.10f, 0.10f, 0.12f, 1.0f };
                glLightfv(GL_LIGHT0, GL_DIFFUSE, dif);
                glLightfv(GL_LIGHT0, GL_AMBIENT, amb);
            }
            glPushMatrix();
            glLoadIdentity();
            glTranslatef(-tx * dist * 0.97f, -ty * dist * 0.95f, -dist);
            glRotatef(t * 1.2f, u[0], u[1], u[2]);       /* slow turn, the open side stays away */
            glRotatef(ang, axis[0], axis[1], axis[2]);
            glScalef(scale, scale, scale);
            /* as the game draws its homeworld: textured, lit, back faces
               culled, no depth test (a convex body) */
            rndLightingEnable(TRUE);
            rndNormalizeEnable(TRUE);
            rndTextureEnable(TRUE);
            glEnable(GL_CULL_FACE);
            glCullFace(GL_BACK);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_BLEND);
            glColor4ub(255, 255, 255, 255);
            meshObjectRender(&mesh->object[0], mesh->localMaterial, gokFeWorldScheme);
            rndTextureEnable(FALSE);
            rndNormalizeEnable(FALSE);
            rndLightingEnable(FALSE);
            glPopMatrix();
        }
    }
    glPopMatrix();
    glMatrixMode(GL_PROJECTION);
    glPopMatrix();
    glMatrixMode(GL_MODELVIEW);
    return TRUE;
}
