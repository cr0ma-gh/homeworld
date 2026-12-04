/*=============================================================================
    gok_ui.h: native (Android) replacement UI for the in-game managers.

    The game thread writes a JSON snapshot of whichever manager is open; the
    Android UI thread reads it and draws its own panels, then sends actions
    back as short text commands ("cm.inc 12") that run on the game thread.
=============================================================================*/
#ifndef GOK_UI_H
#define GOK_UI_H

#ifdef __ANDROID__

/* SDL user event that makes the game thread run queued UI actions */
#define GOK_UEV_UI 0x474F4B0B

typedef struct
{
    char *buf;
    int   len;
    int   cap;
} GokJson;

/* printf-style append of raw JSON text */
void gjf(GokJson *j, const char *fmt, ...);
/* append a quoted, escaped JSON string from a Latin-1 game string */
void gjs(GokJson *j, const char *latin1);

/* per-manager hooks, implemented next to each manager's own state */
void cmUiWrite(GokJson *j);
void cmUiAction(const char *verb, int a, int b);
void rmUiWrite(GokJson *j);
void rmUiAction(const char *verb, int a, int b);
void lmUiWrite(GokJson *j);
void lmUiAction(const char *verb, int a, int b);
void feUiWrite(GokJson *j);

/* game thread */
void gokUiPerFrame(void);
void gokUiDrainActions(void);

#endif /* __ANDROID__ */
#endif /* GOK_UI_H */
