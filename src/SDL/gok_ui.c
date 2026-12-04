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
#include "gok_ui.h"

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
    fe  = !any && !aviIsPlaying && psDirectory[0] == 0 && feStackIndex > 0 && feStack[feStackIndex].screen != NULL;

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
#define GOK_UI_QUEUE 32
#define GOK_UI_ACTLEN 64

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

    if (strncmp(verb, "cm.", 3) == 0)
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

#endif /* __ANDROID__ */
