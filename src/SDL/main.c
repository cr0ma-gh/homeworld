/*============================================================================
    MAIN.C: Main Windows interface for Homeworld game code, including message
        handling and window set-up.

        Created June 1997 by Luke Moloney.
============================================================================*/

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <SDL2/SDL.h>

#include "AIPlayer.h"
#include "AutoLOD.h"
#include "avi.h"
// #include "bink.h"
#include "BTG.h"
#include "Camera.h"
#include "Captaincy.h"
#include "ColPick.h"
#include "CommandLayer.h"
#include "ConsMgr.h"
#include "Debug.h"
#include "Demo.h"
#include "FEReg.h"
#include "File.h"
#include "FontReg.h"
#include "Formation.h"
#include "glinc.h"
#include "Globals.h"
#include "HorseRace.h"
#include "Key.h"
#include "LaunchMgr.h"
#include "main.h"
#include "mainrgn.h"
#include "Memory.h"
#include "mouse.h"
#include "MultiplayerGame.h"
#include "NIS.h"
#include "ObjTypes.h"
#include "Options.h"
#include "Particle.h"
#include "PiePlate.h"
#include "regkey.h"
#include "render.h"
#include "ResearchAPI.h"
#include "ResearchGUI.h"
#include "resource.h"
#include "rinit.h"
#include "Select.h"
#include "Sensors.h"
#include "SoundEvent.h"
#include "soundlow.h"
#include "StringSupport.h"
#include "Subtitle.h"
#include "Tactics.h"
#include "Task.h"
#include "TitanNet.h"
#include "utility.h"
#include "Universe.h"

#ifdef _WIN32
    #define strcasecmp _stricmp
    #include <windows.h>
    #include <winreg.h>
    #include "debugwnd.h"
#endif

#ifdef __EMSCRIPTEN__
#include <emscripten.h>
#endif


/*=============================================================================
    Data:
=============================================================================*/

bool32 mainSafeGL = FALSE;

udword* devTable = NULL;
sdword  devTableLength = 0;

static bool32 mainActuallyQuit = TRUE;

bool32 selectedRES = FALSE;
bool32 selectedDEVICE = TRUE;
bool32 selectedGL = TRUE;

sdword mainReinitRenderer = 0;
static bool32 reinitInProgress = FALSE;

bool32 bMustFree = TRUE;

bool32 mainPlayAVIs;

bool32 windowNeedsDeleting = FALSE;

bool32 mainNoPerspective = FALSE;

bool32 systemActive = FALSE;              //active flag for the program

#ifndef __APPLE__
static char windowTitle[] = "HomeworldSDL";//name of window
#endif

//error strings
char ersWindowInit[] = "Error creating window";

//screen width, height
int MAIN_WindowWidth = 1024;
int MAIN_WindowHeight = 768;
int MAIN_WindowDepth = 32;
int MAIN_WindowWidthActual;
int MAIN_WindowHeightActual;

sdword mainWidthAdd = 0;
sdword mainHeightAdd = 0;

int mainWindowWidth;
int mainWindowHeight;
int mainWindowDepth;
#ifdef _WIN32
void *ghMainWindow = NULL;
void *ghInstance = NULL;
#endif

extern bool32 CompareBigfiles;
extern bool32 IgnoreBigfiles;
extern bool32 LogFileLoads;

//command-line switches and parameters
bool32 mainNoDrawPixels = FALSE;
bool32 mainOutputCRC = FALSE;
bool32 mainNoPalettes = TRUE;
bool32 mainSoftwareDirectDraw = FALSE;
bool32 mainDirectDraw = FALSE;
bool32 mainRasterSkip = FALSE;
bool32 mainDoubleIsTriple = FALSE;
#ifdef __GNUC__
bool32 mainFastFrontend = FALSE;
#else
bool32 mainFastFrontend = TRUE;
#endif
bool32 mainForceSoftware = FALSE;
bool32 mainAutoRenderer = TRUE;
bool32 mainForceKatmai = FALSE;
#ifdef _WINDOWS
bool32 mainAllowKatmai = TRUE;
#else
bool32 mainAllowKatmai = FALSE;
#endif
bool32 mainAllow3DNow = FALSE;
bool32 enableAVI = TRUE;
bool32 mainAllowPacking = TRUE;
bool32 mainOnlyPacking = FALSE;
bool32 gShowDamage = TRUE;
bool32 DebugWindow = FALSE;
sdword MemoryHeapSize = MEM_HeapSizeDefault;
#if MAIN_MOUSE_FREE
bool32 startupClipMouse = TRUE;
#endif
bool32 mouseClipped = FALSE;
sdword showBackgrounds = TRUE;
bool32 showBorder = TRUE;
sdword enableTextures = TRUE;
sdword enableSmoothing = TRUE;
sdword enableStipple = FALSE;
sdword enableTrails = TRUE;
#if TR_NIL_TEXTURE
bool32 GLOBAL_NO_TEXTURES = FALSE;
#endif

bool32 enableMSAA = FALSE;

// turn fullscreen off when debugging so that if the debugger kicks in
// after a crash you don't find yourself locked out and have to reboot...
#if defined(HW_BUILD_FOR_DEBUGGING) 
bool32 fullScreen = FALSE;
#else
bool32 fullScreen = TRUE;
#endif

bool32 slowBlits = FALSE;
#if RND_VISUALIZATION
bool32 dockLines = FALSE;
bool32 gunLines = FALSE;
bool8 RENDER_BOXES;
bool8 RENDER_LIGHTLINES;
#endif
bool32 enableSFX = TRUE;
bool32 enableSpeech = TRUE;
bool32 reverseStereo = FALSE;
bool32 useWaveout = FALSE;
bool32 useDSound = FALSE;
bool32 coopDSound = FALSE;
bool32 accelFirst = FALSE;
bool8 RENDER_BOXES = FALSE;
bool8 RENDER_LIGHTLINES = FALSE;
#if CL_TEXTFEEDBACK
bool32 enableTextFeedback = FALSE;
#endif

#if FEF_TEXTURES_DISABLABLE
bool32 fetEnableTextures = TRUE;
#endif
bool32 noDefaultComputerPlayer = FALSE;
bool8 ComputerPlayerEnabled[MAX_MULTIPLAYER_PLAYERS] = { FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE };
//udword ComputerPlayerLevel[MAX_MULTIPLAYER_PLAYERS] = {2,2,2,2,2,2,2,2};
bool32 gatherStats = FALSE;
bool32 showStatsFight = FALSE;
udword showStatsFightI = 0;
udword showStatsFightJ = 0;
bool32 showStatsFancyFight = FALSE;
char showStatsFancyFightScriptFile[50];
bool32 SecretWON = FALSE;
bool32 forceLAN = FALSE;
bool32 ShortCircuitWON = FALSE;
#if DBW_TO_FILE
bool32 debugToFile = FALSE;
#endif

bool32 debugPacketRecord = FALSE;

bool32 recordPackets = FALSE;
bool32 playPackets = FALSE;
bool32 recordplayPacketsInGame = FALSE;
bool32 recordFakeSendPackets = FALSE;
char recordPacketFileName[MAX_RECORDPACKETFILENAME_STRLEN];
char recordPacketSaveFileName[MAX_RECORDPACKETFILENAME_STRLEN];

bool32 autoSaveDebug = FALSE;

#ifdef DEBUG_TACTICS
    bool32 tacticsOn = TRUE;
#endif
bool32 noRetreat = FALSE;

bool32 noPauseAltTab = FALSE;
bool32 noMinimizeAltTab = FALSE;

//options altered by a password function:
bool32 mainCDCheckEnabled = TRUE;

char networkVersion[MAX_NETWORKVERSION_STRING_LEN] = "HomeworldSDL";

char minorBuildVersion[] = "1.2.0";

char languageVersion[50] = "";    // constructed at beginning of program

// The version string is now constructed as follows:
//
// Network Version TAB Language TAB MinorBuild Version
//
// for example
// "DownloadableRC2\tEnglish\tBuild1"
//
//

// For purposes of games able to play each other on the network, just the networkVersion is consulted
//
// For purposes of whether a patch is required (valid version), the entire versionString (network language build) is consulted
//
// For finding out what directory to get the patch from, only the languageVersion is consulted

char versionString[MAX_VERSION_STRING_LEN] = "";        // constructed at beginning of program


sdword mainWindowTotalWidth = 0;
sdword mainWindowTotalHeight = 0;

bool32 noAuthorization = FALSE;

bool32 determCompPlayer = FALSE;

#if MAIN_SENSOR_LEVEL
udword initialSensorLevel = 0;
#endif

bool32 pilotView = FALSE;

bool32 debugScreenshots = FALSE;
bool32 vanillaMode = FALSE;
extern ubyte UNIVERSE_UPDATE_RATE_SHIFT;

/*=============================================================================
    Functions:
=============================================================================*/

                // guess what?  The game code defines HKEY to 'H' which messes up the registry code.  So the
                // registry code gets to go here
#if 0	/* Not registering command line... */
int RegisterCommandLine(char *commandLine)
{
    HKEY key;

    if (RegOpenKeyEx(HKEY_LOCAL_MACHINE, BASEKEYNAME,
                        0, KEY_SET_VALUE, &key) != ERROR_SUCCESS)
    {
        return FALSE;
    }

    if ((commandLine == NULL) || (commandLine[0] == 0))
    {
        if (RegSetValueEx(key, "CmdLine", 0, REG_SZ, "", 1) != ERROR_SUCCESS)
        {
            RegCloseKey(key);
            return FALSE;
        }
    }
    else
    {
        if (RegSetValueEx(key, "CmdLine", 0, REG_SZ, (BYTE *)commandLine, strlen(commandLine)+1) != ERROR_SUCCESS)
        {
            RegCloseKey(key);
            return FALSE;
        }
    }

    RegCloseKey(key);

    return TRUE;
}
#endif


/*-----------------------------------------------------------------------------
    Command-line parsing functions called when a certain flags are set
-----------------------------------------------------------------------------*/
bool32 HeapSizeSet(char *string)
{
    sscanf(string, "%d", &MemoryHeapSize);
    if (MemoryHeapSize <= MEM_BlockSize * 2)
    {
        MemoryHeapSize = MEM_HeapSizeDefault;
    }
    return TRUE;
}


bool32 EnableFileLoadLog(char *string)
{
    logfileClear(FILELOADSLOG);
    return TRUE;
}

bool32 SelectDevice(char* string)
{
    selectedDEVICE = TRUE;
    return TRUE;
}

bool32 SelectMSGL(char* string)
{
    return TRUE;
}

bool32 EnableRasterSkip(char* string)
{
    mainRasterSkip = TRUE;
    return TRUE;
}

bool32 EnableDoubleIsTriple(char* string)
{
    mainDoubleIsTriple = TRUE;
    return TRUE;
}

bool32 DisableFastFrontend(char* string)
{
    mainFastFrontend = FALSE;
    return TRUE;
}

bool32 EnableGatherStats(char *string)
{
    noDefaultComputerPlayer = TRUE;
    return TRUE;
}

bool32 EnableShowStatsFancyFight(char *string)
{
    showStatsFancyFight = TRUE;
    strcpy(showStatsFancyFightScriptFile,string);
    noDefaultComputerPlayer = TRUE;
    return TRUE;
}

bool32 EnableShowStatsFight(char *string)
{
    sscanf(string, "%d", &showStatsFightI);

    if ((string = strtok(NULL, TS_Delimiters)) == NULL)
        return TRUE;        //error??
    sscanf(string, "%d", &showStatsFightJ);

    showStatsFight = TRUE;

    noDefaultComputerPlayer = TRUE;
    return TRUE;
}

bool32 SpecifyLogFilePath(char *string)
{
    strcpy(logFilePath,string);
    return TRUE;
}


#if NIS_TEST
extern char *nisTestNIS;
extern char *nisTestScript;
bool32 TestNISSet(char *string)
{
    static char staticString[256];

    if ((string = strtok(NULL, TS_Delimiters)) == NULL)
        return TRUE;
    memStrncpy(staticString, string, 255);
    nisTestNIS = staticString;
    return TRUE;
}
bool32 TestNISScriptSet(char *string)
{
    static char staticString[256];

    if ((string = strtok(NULL, TS_Delimiters)) == NULL)
        return TRUE;
    memStrncpy(staticString, string, 255);
    nisTestScript = staticString;
    return TRUE;
}
#endif

#if MAIN_SENSOR_LEVEL
bool32 InitialSensorLevelSet(char *string)
{
    sscanf(string, "%d", &initialSensorLevel);
    return TRUE;
}
#endif

#if LOD_SCALE_DEBUG
bool32 EnableLodScaleDebug(char *string)
{
    sscanf(string, "%f", &lodDebugScaleFactor);
    return TRUE;
}
#endif

bool32 EnableDemoRecord(char *string)
{
    if (!demDemoPlaying)
    {
        demDemoRecording = TRUE;
        strcpy(demDemoFilename, string);
    }
    return TRUE;
}

bool32 EnableDemoPlayback(char *string)
{
    if (!demDemoRecording)
    {
        wasDemoPlaying = demDemoPlaying = TRUE;
        noPauseAltTab = TRUE;
        strcpy(demDemoFilename, string);
    }
    return TRUE;
}

#if DEM_AUTO_DEMO
bool32 AutoDemoWaitSet(char *string)
{
    sscanf(string , "%f", &demAutoDemoWaitTime);
    return TRUE;
}
#endif

bool32 EnablePacketPlay(char *string)
{
    transferCaptaincyDisabled = TRUE;
    strcpy(recordPacketFileName, strtok(NULL, TS_Delimiters));
    return TRUE;
}

bool32 EnablePacketRecord(char *string)
{
    debugPacketRecord = TRUE;
    return TRUE;
}

bool32 EnableDebugSync(char *string)
{
    recordPackets = TRUE;
    logEnable = LOG_VERBOSE;
    autoSaveDebug = TRUE;
    return TRUE;
}

bool32 EnableAutoSaveDebug(char *string)
{
    autoSaveDebug = TRUE;
    return TRUE;
}

bool32 EnableMiniRes(char* string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 320;
    mainWindowHeight = 240;
    return TRUE;
}

bool32 EnableLoRes(char *string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 640;
    mainWindowHeight = 480;
    return TRUE;
}

bool32 EnableHiRes(char *string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 800;
    mainWindowHeight = 600;
    return TRUE;
}

bool32 EnableMegaRes(char *string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 1024;
    mainWindowHeight = 768;
    return TRUE;
}

bool32 EnableUltraRes(char* string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 1280;
    mainWindowHeight = 1024;
    return TRUE;
}

bool32 EnableInsaneRes(char* string)
{
    selectedRES = TRUE;
    mainWindowWidth  = 1600;
    mainWindowHeight = 1200;
    return TRUE;
}

bool32 Enable32Bit(char* string)
{
    selectedRES = TRUE;
    MAIN_WindowDepth = 32;
    return TRUE;
}

bool32 Enable16Bit(char* string)
{
    selectedRES = TRUE;
    MAIN_WindowDepth = 16;
    return TRUE;
}

bool32 Enable24Bit(char* string)
{
    selectedRES = TRUE;
    MAIN_WindowDepth = 24;
    return TRUE;
}

#ifdef GOD_LIKE_SYNC_CHECKING

#define GUESS_NUM_SHIPS     400
bool32 syncDumpInit(char *string1)
{
    if(sscanf(string1,"%d!%d",&syncDumpWindowSize,&syncDumpGranularity) != 2)
    {
        return FALSE;
    }
    syncDumpOn = TRUE;
    syncDumpWindowPos=0;
    syncDumpGranTrack=0;

    //MemoryHeapSize += sizeof(Ship)*400*syncDumpWindowSize;
    return TRUE;
}
#endif


/*-----------------------------------------------------------------------------
    Structures used for command paramters and help
-----------------------------------------------------------------------------*/
#define entryFn(command, func, help)        {COF_Visible, command, func, NULL, 0, help}
#define entryVr(command, var, value, help)  {COF_Visible, command, NULL, &var, value, help}
#define entryFV(command, func, var, value, help)   {COF_Visible, command, func, &var, value, help}
#define entryFnParam(command, func, help)        {COF_Visible | COF_NextToken, command, func, NULL, 0, help}
#define entryFVParam(command, func, var, help)   {COF_Visible | COF_NextToken, command, func, &var, value, help}
#define entryFnHidden(command, func, help)        {0, command, func, NULL, 0, help}
#define entryVrHidden(command, var, value, help)  {0, command, NULL, &var, value, help}
#define entryFVHidden(command, func, var, value, help)   {0, command, func, &var, value, help}
#define entryFnParamHidden(command, func, help)        {COF_NextToken, command, func, NULL, 0, help}
#define entryFVParamHidden(command, func, var, help)   {COF_NextToken, command, func, &var, value, help}
#define entryComment(comment)               {COF_Visible, comment, NULL, NULL, 0, NULL}
commandoption commandOptions[] =
{
#ifdef HW_BUILD_FOR_DEBUGGING
    entryComment("DEBUGGING OPTIONS"),//-----------------------------------------------------
    entryVr("/debug",               DebugWindow, TRUE,                  " - Enable debug window."),
    entryVr("/nodebugInt",          dbgAllowInterrupts, FALSE,          " - Fatal errors don't generate an interrupt before exiting."),
#if DBW_TO_FILE
    entryVr("/debugToFile",         debugToFile, TRUE,                  " - output debugging info to a file."),
#endif
#else
    entryVrHidden("/debug",         DebugWindow, TRUE,                  " - Enable debug window."),
    entryVrHidden("/nodebugInt",    dbgAllowInterrupts, FALSE,          " - Fatal errors don't generate an interrupt before exiting."),
#if DBW_TO_FILE
    entryVrHidden("/debugToFile",   debugToFile, TRUE,                  " - output debugging info to a file."),
#endif
#endif
#if RANDOM_DEBUG_CALL_SEQ
    entryVr("/ranCallerDebug",      ranCallerDebug, TRUE,               " - debug non-deterministic calling of random numbers."),
#endif
#ifdef HW_BUILD_FOR_DEBUGGING
    entryFn("/autosavedebug",       EnableAutoSaveDebug,                " autosaves game frequently"),
#endif

    entryComment("SYSTEM OPTIONS"), //-----------------------------------------------------
    entryFnParam("/heap",           HeapSizeSet,                        " <n> - Sets size of global memory heap to [n]."),
    entryFnParam("/bigoverride",    fileOverrideBigPathSet,             " <path> - Sets path to search for opening files."),
    entryFnParam("/CDpath",         fileCDROMPathSet,                   " <path> - Sets path to CD-ROM in case of ambiguity."),
    entryFnParam("/settingspath",   fileUserSettingsPathSet,            " <path> - Sets the path to store settings, saved games, and screenshots (defaults to ~/.homeworld)."),
#if MAIN_MOUSE_FREE
#ifdef HW_BUILD_FOR_DEBUGGING
    entryVr("/freemouse",           startupClipMouse, FALSE,            " - Mouse free to move about entire screen at startup.  Use <CTRL>F11 to toggle during play."),
#else
    entryVrHidden("/freemouse",     startupClipMouse, FALSE,            " - Mouse free to move about entire screen at startup.  Use <CTRL>F11 to toggle during play."),
#endif
#endif
    entryVr("/ignoreBigfiles",      IgnoreBigfiles, TRUE,               " - don't use anything from bigfile(s)"),
#ifdef HW_BUILD_FOR_DEBUGGING
    entryFV("/logFileLoads",        EnableFileLoadLog,LogFileLoads,TRUE," - create log of data files loaded"),
#endif

    entryComment("PROCESSOR OPTIONS"),//-----------------------------------------------------
    entryVr("/enableSSE",           mainAllowKatmai, TRUE,              " - allow use of SSE if support is detected."),
    entryVr("/forceSSE",            mainForceKatmai, TRUE,              " - force usage of SSE even if determined to be unavailable."),
    entryVr("/enable3DNow",         mainAllow3DNow, TRUE,               " - allow use of 3DNow! if support is detected."),

    entryComment("SOUND OPTIONS"),  //-----------------------------------------------------
#if SE_DEBUG
    entryVr("/noSound",             enableSFX, FALSE,                   " - turn all sound effects off."),
    entryVr("/noSpeech",            enableSpeech, FALSE,                " - turn all speech off."),
#endif
    entryVr("/dsound",              useDSound, TRUE,                    " - forces mixer to write to DirectSound driver, even if driver reports not certified."),
    entryVr("/dsoundCoop",          coopDSound, TRUE,                   " - switches to co-operative mode of DirectSound (if supported) to allow sharing with other applications."),
    entryVr("/waveout",             useWaveout, TRUE,                   " - forces mixer to write to Waveout even if a DirectSound supported object is available."),
    entryVr("/reverseStereo",       reverseStereo, TRUE,                " - swap the left and right audio channels."),

    entryComment("DETAIL OPTIONS"), //-----------------------------------------------------
    entryFn("/rasterSkip",          EnableRasterSkip,                   " - enable interlaced display with software renderer."),
    entryVr("/noBG",                showBackgrounds, FALSE,             " - disable display of galaxy backgrounds."),
    entryVr("/noFilter",            texLinearFiltering,FALSE,           " - disable bi-linear filtering of textures."),
    entryVr("/noSmooth",            enableSmoothing, FALSE,             " - do not use polygon smoothing."),
#if TR_NIL_TEXTURE
    entryVr("/nilTexture",          GLOBAL_NO_TEXTURES,TRUE,            " - don't ever load textures at all."),
#endif
#if ETG_DISABLEABLE
    entryVr("/noEffects",           etgEffectsEnabled,FALSE,            " - disable all effects (Debug only)."),
#endif
#if FEF_TEXTURES_DISABLABLE
    entryVr("/NoFETextures",        fetEnableTextures, FALSE,           " - turns off front end textures"),
#endif
    entryVr("/stipple",             enableStipple, TRUE,                " - enable stipple alpha with software renderer."),
    entryVr("/noShowDamage",        gShowDamage, FALSE,                 " - Disables showing ship damage effects."),
    entryVr("/msaa",                enableMSAA, TRUE,                   " - Enable multisample anti-aliasing (MSAA)."),

    entryComment("VIDEO MODE OPTIONS"),//-----------------------------------------------------
    entryVr("/safeGL",              mainSafeGL, TRUE,                   " - don't use possibly buggy optimized features of OpenGL for rendering."),
    entryFn("/triple",              EnableDoubleIsTriple,               " - use when frontend menus are flickering madly."),
    entryVr("/nodrawpixels",        mainNoDrawPixels, TRUE,             " - use when background images don't appear while loading."),
    entryVr("/noswddraw",           mainSoftwareDirectDraw, FALSE,      " - don't use DirectDraw for the software renderer."),
    entryVr("/noglddraw",           mainDirectDraw, FALSE,              " - don't use DirectDraw to setup OpenGL renderers."),
    entryVr("/sw",                  mainForceSoftware, TRUE,            " - reset rendering system to defaults at startup."),
    entryVrHidden("/noSavedMode",   mainAutoRenderer, FALSE,            " - disable recovery of previous display mode."),
    entryFn("/noFastFE",            DisableFastFrontend,                " - disable fast frontend rendering."),
    entryVr("/fullscreen",          fullScreen, TRUE,                   " - display fullscreen with software renderer (default)."),
    entryVr("/window",              fullScreen, FALSE,                  " - display in a window."),
    entryVr("/noBorder",            showBorder, FALSE,                  " - no border on window."),
    entryFnHidden("/minny",           EnableMiniRes,                      " - run at 320x240 resolution."),
    entryFn("/640",                 EnableLoRes,                        " - run at 640x480 resolution (default)."),
    entryFn("/800",                 EnableHiRes,                        " - run at 800x600 resolution."),
    entryFn("/1024",                EnableMegaRes,                      " - run at 1024x768 resolution."),
    entryFn("/1280",                EnableUltraRes,                     " - run at 1280x1024 resolution."),
    entryFn("/1600",                EnableInsaneRes,                    " - run at 1600x1200 resolution."),
//    entryFn("/d16",                 Enable16Bit,                        " - run in 16 bits of colour."),
//    entryFn("/d24",                 Enable24Bit,                        " - run in 24 bits of colour."),
//    entryFn("/d32",                 Enable32Bit,                        " - run in 32 bits of colour."),
//    entryVr("/truecolor",           trueColor, TRUE,                    " - try 24bit modes before 15/16bit."),
//    entryVr("/slowBlits",           slowBlits, TRUE,                    " - use slow screen blits if the default is buggy."),
    entryFnParam("/device",         SelectDevice,                       " <dev> - select an rGL device by name, eg. sw, fx."),
//    entryFV("/gl",                  SelectMSGL, selectedGL, TRUE,       " - select default OpenGL as renderer."),
    entryVr("/nohint",              mainNoPerspective, TRUE,            " - disable usage of OpenGL perspective correction hints."),
    entryVrHidden("/noPause",             noPauseAltTab, TRUE,                " - don't pause when you alt-tab."),
    entryVrHidden("/noMinimize",          noMinimizeAltTab, TRUE,             " - don't minimize when you alt-tab."),

#ifdef HW_BUILD_FOR_DEBUGGING
    entryComment("CHEATS AND SHORTCUTS"),         //-----------------------------------------------------
#if CM_CHEAP_SHIPS
    entryVr("/cheapShips",          cmCheapShips, TRUE,                 " - ships only cost 1 RU."),
#endif
#if MAIN_SENSOR_LEVEL
    entryFnParam("/sensorLevel" ,   InitialSensorLevelSet,              " <n> - set initial sensors level (0.. 2).  Default is 0."),
#endif
    entryVr("/noCompPlayer",        noDefaultComputerPlayer, TRUE,      " - disable default computer players"),
#ifdef DEBUG_TACTICS
    entryVr("/notactics",           tacticsOn, FALSE,                   " - Disables tactics."),
#endif
    entryVr("/noretreat",           noRetreat, TRUE,                    " - disables the 'retreat' feature of tactics"),
#endif
    entryVrHidden("/disableAVI",    enableAVI,FALSE,                    " - don't display intro sequences."),

#if RND_VISUALIZATION
    entryComment("VISUALIZATION"),  //-----------------------------------------------------
    entryVr("/dockLines",           dockLines, TRUE,                    " - show dock lines."),
    entryVr("/gunLines",            gunLines, TRUE,                     " - show gun lines."),
    entryVr("/lightLines",          RENDER_LIGHTLINES, TRUE,            " - show light lines (Debug only)."),
    entryVr("/boxes",               RENDER_BOXES, TRUE,                 " - render bounding bowties on the ships."),
#endif
#if CL_TEXTFEEDBACK
    entryVr("/textFeedback",        enableTextFeedback, TRUE,           " - enable text feedback for in game commands."),
#endif
#if TR_DEBUG_TEXTURES
    entryVr("/specialTextures",     trSpecialTextures, TRUE,            " - enable special debugging textures."),
#endif
#if MESH_MORPH_DEBUG
    entryVr("/morphDebug",          meshMorphDebug, TRUE,               " - enable debugging of morphed mesh rendering code."),
#endif
#if LOD_SCALE_DEBUG
    entryFnParam("/lodScaleDebug",  EnableLodScaleDebug,                " - enable fixing a LOD scale factor."),
#endif
#if MR_CAN_FOCUS_ROIDS
    entryVr("/focusRoids",          mrCanFocusRoids, TRUE,              " - enable focussing on asteroids and dust clouds."),
#endif
#if PIE_VISUALIZE_EXTENTS
    entryVr("/showExtents",         pieVisualizeExtents, TRUE,          " - draw elliptical universe extents."),
#endif
#if UNIV_SHIP_LOADFREE_LOG
    entryVr("/loadFreeLog",         univLoadFreeLog, TRUE,              " - enable logging of what was loaded and freed between missions."),
#endif
#ifdef HW_BUILD_FOR_DEBUGGING
    entryVr("/NoBind",              bkDisableKeyRemap, TRUE,            " - disable key bindings so that debug keys work."),
#else
    entryVrHidden("/NoBind",        bkDisableKeyRemap, TRUE,            " - disable key bindings so that debug keys work."),
#endif

#ifdef HW_BUILD_FOR_DEBUGGING
    entryComment("COMPUTER PLAYER AND STATS"),//-----------------------------------------------------
//    {"/compPlayer",  EnableComputerPlayers, "=01234567 to enable all computer players"},
    entryVr("/aiplayerLog",         aiplayerLogEnable, TRUE,            " - enable AI Player Logging"),
    entryVr("/determCompPlayer",    determCompPlayer, TRUE,             " - makes computer players deterministic"),
    entryFV("/gatherStats",         EnableGatherStats, gatherStats, TRUE,"- enable gathering of stats"),
    entryFnParam("/showStatsFight", EnableShowStatsFight,               "=<i,j> to show stats fight i,j"),
    entryFnParam("/showStatsFancyFight", EnableShowStatsFancyFight,     "=filename.script"),
#endif

#ifdef HW_BUILD_FOR_DEBUGGING
    entryComment("NETWORK PLAY"),   //-----------------------------------------------------
    //entryVr("/captaincyLogOff",     captaincyLogEnable, FALSE,          " - turns off captaincy log file" ),
    //entryVr("/captaincyLogOn",      captaincyLogEnable, TRUE,           " - turns on captaincy log file" ),
    entryVr("/logOff",              logEnable, LOG_OFF,                 " - turns of network logging file"),
    entryVr("/logOn",               logEnable, LOG_ON,                  " - turns network logging file on"),
    entryVr("/logOnVerbose",        logEnable, LOG_VERBOSE,             " - turns verbose network logging file on"),
    entryFnParam("/logFilePath",    SpecifyLogFilePath,                 "=filepath.txt"),
    entryFn("/debugSync",           EnableDebugSync,                    " autosaves game frequently, records packets, logonverbose" ),
    entryVrHidden("/noWon",         SecretWON, TRUE,                    " - no WON stuff" ),
    entryVr("/forceLAN",            forceLAN, TRUE,                     " - allow LAN play regardless of version" ),
    entryVrHidden("/noAuth",        noAuthorization, TRUE,              " - Disables WON Login"),
    entryVrHidden("/shortWon",      ShortCircuitWON, TRUE,              " - short circuit WON stuff" ),
#else
    entryVrHidden("/logOff",        logEnable, LOG_OFF,                 " - turns of network logging file"),
    entryVrHidden("/logOn",         logEnable, LOG_ON,                  " - turns network logging file on"),
    entryVrHidden("/logOnVerbose",  logEnable, LOG_VERBOSE,             " - turns verbose network logging file on"),
    entryFnParamHidden("/logFilePath",SpecifyLogFilePath,               "=filepath.txt"),
//!!!shortwon in release mode!!!    entryVrHidden("/shortWon",      ShortCircuitWON, TRUE,              " - short circuit WON stuff" ),
#endif
#ifdef DEBUG_GAME_STATS
    entryVr("/statLogOn",           statLogOn, TRUE,                    " - generates game stats log file"),
#endif
#ifdef GOD_LIKE_SYNC_CHECKING
    entryFnParam("/BryceAndDrewAreGods", syncDumpInit,                  "=<X>!<Y>   X = size of SyncDumpWindow  Y = granularity in universe Frames"),
#endif

#if NIS_PRINT_INFO
    entryComment("NIS OPTIONS"),    //-----------------------------------------------------
#endif
#if NIS_TEST
    entryFn("/testNIS" ,            TestNISSet,                         " <nisFile> - enables NIS testing mode using [nisFile]."),
    entryFn("/testNISScript",       TestNISScriptSet,                   " <scriptFile> - enables NIS testing mode using [scriptFile]."),
#endif
#if NIS_PRINT_INFO
    entryVr("/nisCounter",          nisPrintInfo,TRUE,                  " - display nis time index info by default."),
    entryVr("/nisNoLockout",        nisNoLockout, TRUE,                 " - don't lock out the interface when playing an NIS."),
#endif

/*
    entryComment("RECORDED DEMOS"), //-----------------------------------------------------
    entryFnParam("/demoRecord",     EnableDemoRecord,                   " <fileName> - record a demo."),
    entryFnParam("/demoPlay",       EnableDemoPlayback,                 " <fileName> - play a demo."),
*/
#ifdef HW_BUILD_FOR_DEBUGGING
    entryFV("/packetRecord",        EnablePacketRecord, recordPackets, TRUE, " - record packets of this multiplayer game"),
    entryFV("/packetPlay",          EnablePacketPlay, playPackets, TRUE," <fileName> - play back packet recording"),
#else
    entryFVHidden("/packetRecord",  EnablePacketRecord, recordPackets, TRUE, " - record packets of this multiplayer game"),
    entryFVHidden("/packetPlay",    EnablePacketPlay, playPackets, TRUE," <fileName> - play back packet recording"),
#endif

    //entryVr("/compareBigfiles",     CompareBigfiles, TRUE,              " - file by file, use most recent (bigfile/filesystem)"),
#if DEM_AUTO_DEMO
    entryVr("/disableAutoDemos",    demAutoDemo,FALSE,                  " - don't automatically play demos."),
    entryFnParam("/autoDemoWait",   AutoDemoWaitSet,                    " <seconds> - time to wait on main screen before starting a demo."),
#endif
#if DEM_FAKE_RENDER_SWITCH
    entryVr("/disableFakeRenders",  demFakeRenders,FALSE,               " - disable feature where playback will try to keep up with recorded demo."),
#endif

    entryComment("TEXTURES"),       //-----------------------------------------------------
    entryVr("/nopal",               mainNoPalettes, TRUE,               " - disable paletted texture support."),
/*
    entryVrHidden("/allowPacking",  mainAllowPacking, TRUE,             " - use the packed textures if available (default)."),
    entryVr("/disablePacking",      mainAllowPacking, FALSE,            " - don't use the packed textures if available."),
#ifdef HW_BUILD_FOR_DEBUGGING
    entryVr("/onlyPacking",         mainOnlyPacking, TRUE,              " - only display packed textures."),
#endif
*/

    entryComment("MISC OPTIONS"),   //-----------------------------------------------------
    entryVrHidden("/smCentreCamera",      smCentreWorldPlane, FALSE,          " - centres the SM world plane about 0,0,0 rather than the camera."),

    entryVrHidden("/closeCaptioned",      subCloseCaptionsEnabled, TRUE,      " - close captioned for the hearing impared."),
    entryVr("/pilotView",           pilotView, TRUE, " - enable pilot view.  Focus on single ship and hit Q to toggle."),

    entryVr("/debugScreenshots",    debugScreenshots, TRUE, " - take screenshots from all single-player missions for render debugging then exit."),
    entryVr("/vanilla",              vanillaMode, TRUE, " - restore original engine behaviour (Universe update rate)."),

    END_COMMAND_OPTION,
};

/*-----------------------------------------------------------------------------
    Name        : DebugHelpDefault
    Description : Print out command-line usage help to a dialog box
    Inputs      : string - the unrecognized command-line switch that causes this help.
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
char *gHelpString;
void DebugHelpDefault(char *string)
{
    sdword index, length;

    //calc length of help string
    length = strlen("Invalid or unrecognised command line option: '%s'\n");
    length += strlen(string);
    for (index = 0; commandOptions[index].parameter; index++)
    {
        if (!bitTest(commandOptions[index].flags, COF_Visible))
        {
            continue;
        }
        if (commandOptions[index].helpString == NULL)
        {                                                   //no help string: it's a comment
            length += strlen(commandOptions[index].parameter) + 2;//just length of comment
        }
        else
        {                                                   //else it's a real command line option
            length += strlen(commandOptions[index].helpString); //length of help string
            length += strlen(commandOptions[index].parameter) + MCL_IndentSpace;//parameter string
        }
        length += 2;                                        //and a newline
    }

    if ((gHelpString = malloc(length)) == NULL)              //allocate string
    {
        /*MessageBox(NULL, "Cannot allocate memory for help.", "Command-Line Usage", MB_OK | MB_APPLMODAL);*/
        fprintf(stderr, "Cannot allocate memory for help.\n");
        return;
    }

    //copy all help strings into one
    sprintf(gHelpString, "Invalid or unrecognised command line option: '%s'\n", string);
    for (index = 0; commandOptions[index].parameter; index++)
    {
        if (!bitTest(commandOptions[index].flags, COF_Visible))
        {
            continue;
        }
        if (commandOptions[index].helpString == NULL)
        {                                                   //no help string: it's a comment
            strcat(gHelpString, "\n");
            strcat(gHelpString, commandOptions[index].parameter);
            strcat(gHelpString, "\n");
        }
        else
        {                                                   //else it's a real command line option
            sprintf(gHelpString + strlen(gHelpString), "    %s%s\n", commandOptions[index].parameter, commandOptions[index].helpString);
            //                                            ^ MCL_IndentSpace spaces
        }
    }

    /*DialogBox(ghInstance, MAKEINTRESOURCE(IDD_CommandLine), NULL, CommandLineFunction);*/
    printf("%s", gHelpString);
    free(gHelpString);                                       //done with string, free it
}

/*-----------------------------------------------------------------------------
    Name        : ProcessCommandLine
    Description : Process all defined command-lien flags
    Inputs      : argc - Number of command-line arguments
                  argv - Array of command-line arguments
    Outputs     : sets command-line switch variables
    Return      : void
    Remarks:
        Here are the command-line switches for Homeworld:
            -debug: Enable debug window by setting the DebugWindow flag
----------------------------------------------------------------------------*/
sdword ProcessCommandLine (int argc, char* argv[])
{
    char* string;
    sdword index;
    int i;

    for (i = 1; i < argc; i++)  // Skip the executable name.
    {
        string = argv[i];
        if (string[0] == '-')
        {
            string[0] = '/';
        }
        for (index = 0; commandOptions[index].parameter; index++)
        {
            if (commandOptions[index].helpString == NULL)
            {                                               //don't compare against comment lines
                continue;
            }
            if (!strcasecmp(string, commandOptions[index].parameter))
            {                                               //if this is the correct option
                dbgAssertOrIgnore(commandOptions[index].variableToModify || commandOptions[index].function);
                if (commandOptions[index].variableToModify != NULL)
                {                                           //set a variable if applicable
                    *((udword *)(commandOptions[index].variableToModify)) = commandOptions[index].valueToSet;
                }
                if (commandOptions[index].function != NULL)
                {                                           //call the function associated, if applicable
                    if (bitTest(commandOptions[index].flags, COF_NextToken))
                    {                                       //does the function take next token as a parameter?
                        if (++i == argc)                    //get next token
                        {                                   //if no next token
                            break;                          //print usage
                        }
                        string = argv[i];
                    }
                    if(!commandOptions[index].function(string))
                    {
                        //error occured in parsing function
                        break;
                    }
                }
                break;
            }
        }

        if (!commandOptions[index].parameter)
        {
            DebugHelpDefault(string);                       //no string found, print help
            return(-1);
        }
    }
    return(OKAY);
}

/*-----------------------------------------------------------------------------
    Name        : CommandProcess
    Description : processes command messages sent to WindowProc
    Inputs      : Same as WindowProc without the message WM_COMMAND integer
    Outputs     :
    Return      : void
----------------------------------------------------------------------------*/
/*void CommandProcess(HWND hWnd, WPARAM wParam, LPARAM lParam)*/
void CommandProcess(int code)
{
    SDL_Event e;

    switch (code)
    {
        case CID_ExitError:
            e.quit.type = SDL_QUIT;
            SDL_PushEvent(&e);

            break;
        case CID_ExitOK:
            e.quit.type = SDL_QUIT;
            SDL_PushEvent(&e);

            break;
    }
}

filehandle mainGetDevStatsHandle(char *filepath) {
    if (!fopen (filepath, "r")) {
        return 0;
    }
    return fileOpen(filepath, FF_IgnorePrepend | FF_TextMode | FF_IgnoreBIG);
}

/*-----------------------------------------------------------------------------
devstat init startup removed
----------------------------------------------------------------------------*/

/*-----------------------------------------------------------------------------

    Name        : mainDevStatsShutdown
    Description : release memory used by the devstats table
    Inputs      :
    Outputs     :
    Return      :

fixme: This section was called devstats shutdown but seems to be more. Cleanup required...
----------------------------------------------------------------------------*/
void mainDevStatsShutdown(void)
{
    if (devTable != NULL)
    {
        free(devTable);
        devTable = NULL;
    }
}

void IntroDeactivateMe()
{
#ifndef __ANDROID__
    sounddeactivate(TRUE);
#endif

#if 0	/* Bink, no? */
    if (!binkDonePlaying)
    {
        binkPause(TRUE);
        hwSetRes(0, 0, 0);
    }
#endif

    wasDemoPlaying = demDemoPlaying;                        //save demo playback state
    demDemoPlaying = FALSE;                                 //stop the demo playback for now

#if MAIN_MOUSE_FREE
    if (utySystemStarted)
    {
        utyClipMouse(FALSE);
    }
#endif
    utyTaskTimerClear();                                    //clear pending timer ticks
    keyClearAll();
    keyBufferClear();
    systemActive = FALSE;
}

void IntroActivateMe()
{
    sounddeactivate(FALSE);
#ifdef __ANDROID__
    SDL_PauseAudio(FALSE);
#endif

    /*hwSetRes(-1, -1, -1);*/

    demDemoPlaying = wasDemoPlaying;                        //keep playing demo if it was playing when we minimized
#if MAIN_MOUSE_FREE
    if (utySystemStarted)
    {
        utyClipMouse(startupClipMouse);                     //optionally trap the mouse
    }
#endif
    systemActive = TRUE;

    utyForceTopmost(fullScreen);
    SDL_ShowCursor(SDL_DISABLE);
    //make sure that the mouse is rotating properly when we come back
    utyMouseButtonsClear();

    keyClearAll();
    keyBufferClear();
    mrTacticalOverlayState(utyCapsLockToggleState());

#if 0	/* More bink... */
    if (!binkDonePlaying)
    {
        binkPause(FALSE);
    }
#endif
}

/*-----------------------------------------------------------------------------
    Name        : DeactivateMe
    Description : deactivates this application and suspends processing
    Inputs      : hWnd
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void DeactivateMe()
{
#ifndef __ANDROID__
    /* Desktop: full pause path (Alt-Tab on Windows). Mixer transitions to
       STOPPED and SDL_PauseAudio(TRUE) is called via soundfeedercb. */
    sounddeactivate(TRUE);
#else
    /* Android: skip sounddeactivate() on background. The SDL activity already
       pauses the native thread (so no engine tick happens, no new sound events
       queue), and Android's audio focus / OpenSL ES handles the device side.
       Calling sounddeactivate(TRUE) here flipped bSoundDeactivated and made the
       mixer transition to SOUND_STOPPED + SDL_PauseAudio(TRUE) inside
       soundfeedercb -- after which the resume path failed to bring the audio
       device back up cleanly, leaving the game silent after returning from
       background. Leave the mixer flags alone and let ActivateMe force-unpause. */
#endif

    wasDemoPlaying = demDemoPlaying;                        //save demo playback state
    demDemoPlaying = FALSE;                                 //stop the demo playback for now

#if MAIN_MOUSE_FREE
    utyClipMouse(FALSE);
#endif
    utyTaskTimerClear();                                    //clear pending timer ticks
#ifndef __ANDROID__
    if (multiPlayerGame || noPauseAltTab)
    {                                                       //only stop rendering if it's single player
        taskSavePauseStatus();
        taskPause(utyRenderTask);
        taskPause(regTaskHandle);
    }
    else
    {
        taskFreezeAll();                                    //stop all tasks
    }
#else
    /* Android: SDL pauses the native thread itself on activity pause, so engine
       tasks don't tick anyway. Don't freeze them -- the soundeventtask among
       others would stay in TF_Paused after resume if anything goes wrong with
       the bit-restore path, leaving sound events unprocessed. */
#endif
    keyClearAll();
    keyBufferClear();
    systemActive = FALSE;

#if 0	/* Bink stuff... */
    if (!binkDonePlaying)
    {
        binkPause(TRUE);
    }
#endif
    /*
    if (utyTest2(SS2_ToggleKeys))
    {
        utyToggleKeyStatesRestore();
    }
    */
}

/*-----------------------------------------------------------------------------
    Name        : ActivateMe
    Description : activates this application and resumes processing
    Inputs      : hWnd
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void ActivateMe()
{
    sounddeactivate(FALSE);
#ifdef __ANDROID__
    /* Belt-and-braces: ensure the audio device is unpaused after the activity
       returns from background. DeactivateMe on Android skipped sounddeactivate
       so bSoundDeactivated stayed FALSE, but SDL's audio device may have been
       paused internally on activity pause. Re-arm it explicitly. */
    SDL_PauseAudio(FALSE);
#endif

    demDemoPlaying = wasDemoPlaying;                        //keep playing demo if it was playing when we minimized

    feRenderEverything = TRUE;

#if MAIN_MOUSE_FREE
    if (utySystemStarted)
    {
        utyClipMouse(startupClipMouse);                     //optionally trap the mouse
    }
#endif
#ifndef __ANDROID__
    if (utySystemStarted)
    {                                                       //if game has started
        taskResumeAll();                                    //resume all tasks
    }
#else
    /* Android: tasks were never frozen in DeactivateMe so don't resume them.
       (Calling taskResumeAll() would clobber TF_PauseSave bits set by other
       systems, e.g. an explicit in-game pause.) */
#endif
    systemActive = TRUE;

    utyForceTopmost(fullScreen);
    SDL_ShowCursor(SDL_DISABLE);
    //make sure that the mouse is rotating proper when we come back
    utyMouseButtonsClear();

    keyClearAll();
    keyBufferClear();

    hrBackgroundReinit = TRUE;
    /*
    if (utyTest2(SS2_ToggleKeys))
    {
        utyToggleKeyStatesSave();
    }
    */
    mrTacticalOverlayState(utyCapsLockToggleState());

#if 0	/* Bink stuff... */
    if (!binkDonePlaying)
    {
        binkPause(FALSE);
    }
#endif
}

/*-----------------------------------------------------------------------------
    Name        : mainFreeLibraries
    Description : Release references to possible GL libraries.
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainFreeLibraries(void)
{
}

/*-----------------------------------------------------------------------------
    Name        : mainRescaleMainWindow
    Description : rescale the main window (ghMainWindow) and call fn to
                  reinit game systems that require it
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainRescaleMainWindow(void)
{
    /* Maybe? */
#if 0
    bool32 wasClipped;

    mainWindowTotalWidth  = MAIN_WindowWidth  + mainWidthAdd;
    mainWindowTotalHeight = MAIN_WindowHeight + mainHeightAdd;

    wasClipped = mouseClipped;
    utyClipMouse(FALSE);

    SetWindowPos(ghMainWindow, HWND_TOP,
                 0, 0,
                 mainWindowTotalWidth, mainWindowTotalHeight,
                 (showBorder) ? SWP_DRAWFRAME : 0);

    if (wasClipped)
    {
        utyClipMouse(TRUE);
    }
#endif

    (void)utyChangeResolution(MAIN_WindowWidth, MAIN_WindowHeight, MAIN_WindowDepth);
}

/*-----------------------------------------------------------------------------
    Name        : mainStartupGL
    Description : startup an OpenGL renderer
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
bool32 mainStartupGL(char* data)
{
    rndinitdata renderData;

    mainRescaleMainWindow();

    renderData.width = MAIN_WindowWidth;
    renderData.height = MAIN_WindowHeight;
#ifdef _WIN32
    renderData.hWnd = ghMainWindow;
#endif
    renderData.hWnd = 0;
    if (!rndSmallInit(&renderData, TRUE))
    {
        return FALSE;
    }

    utyForceTopmost(fullScreen);

    return TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : mainMemAlloc
    Description : memory allocation wrapper (for rGL's benefit)
    Inputs      : len - amount of memory to allocate (bytes)
                  name - name of the memory handle
                  flags - flags for allocation, currently ignored
    Outputs     :
    Return      : pointer to new memory, or NULL if none available
----------------------------------------------------------------------------*/
void* mainMemAlloc(GLint len, char* name, GLuint flags)
{
    return memAllocAttempt(len, name, NonVolatile | ExtendedPool);
}

/*-----------------------------------------------------------------------------
    Name        : mainMemFree
    Description : memory free wrapper (for rGL's benefit)
    Inputs      : pointer - the memory pointer to free
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainMemFree(void* pointer)
{
    memFree(pointer);
}

/*-----------------------------------------------------------------------------
    Name        : mainStartupParticularRGL
    Description : startup rGL as a renderer and activate a particular device
    Inputs      : device - rGL device name
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
bool32 mainStartupParticularRGL(char* device, char* data)
{
    rndinitdata renderData;

    mainRescaleMainWindow();

    renderData.width = MAIN_WindowWidth;
    renderData.height = MAIN_WindowHeight;
#ifdef _WIN32
    renderData.hWnd = ghMainWindow;
#endif
    renderData.hWnd = 0;
    if (!rndSmallInit(&renderData, FALSE))
    {
        return FALSE;
    }

    utyForceTopmost(fullScreen);

    return TRUE;
}

void mainDestroyWindow(void)
{
    mainActuallyQuit = FALSE;

    mainWindowTotalWidth  = MAIN_WindowWidth  + mainWidthAdd;
    mainWindowTotalHeight = MAIN_WindowHeight + mainHeightAdd;

#ifdef _WIN32
    if (DebugWindow)
    {
        //dbwClose();
    }
#endif

//    mainUnregisterClass(ghInstance);
//    mainRegisterClass(ghInstance);

    utyForceTopmost(fullScreen);

#ifdef _WIN32
    if (DebugWindow)
    {
        /* If porting this back to Windows, you'll need to get a hold of
           values for these (hWnd is in the SDL_SysWMinfo structure, hInst
           would need to be acquired through Windows API calls). */
        //dbwStart((udword)ghInstance, (udword)ghMainWindow);
    }
#endif
}

/*-----------------------------------------------------------------------------
    Name        : mainShutdownGL
    Description : shutdown a GL renderer
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainShutdownGL(void)
{
    rndClose();

    /*hwDeleteWindow();*/
    mainDestroyWindow();
}

/*-----------------------------------------------------------------------------
    Name        : mainShutdownRGL
    Description : shutdown rGL as a renderer
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainShutdownRGL(void)
{
    rndClose();
    mainDestroyWindow();
}

/*-----------------------------------------------------------------------------
    Name        : mainResetRender
    Description : inform necessary modules that the renderer is switching
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainResetRender(void)
{
    rndResetGLState();
    feRenderEverything = TRUE;
    frReset();
    ferReset();
    mouseReset();
    feReset();
    if (!reinitInProgress)
    {
        trReload();
    }
}

/*-----------------------------------------------------------------------------
    Name        : mainCloseRender
    Description : free module textures, call reset render
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainCloseRender(void)
{
    partShutdown();
    ferReset();
    cpTexturesPurge();
    lmFreeTextures();
    cpPreviewImageDelete();
    btgCloseTextures();
    cmCloseTextures();
    rmGUIShutdown();
    mainResetRender();

    if (!reinitInProgress)
    {
        trSetAllPending(FALSE);
        trNoPalShutdown();
    }
}

/*-----------------------------------------------------------------------------
    Name        : mainOpenRender
    Description : call reset render
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainOpenRender(void)
{
    trNoPalStartup();
    mainResetRender();
    rmGUIStartup();
    cmLoadTextures();
    btgLoadTextures();
    lmLoadTextures();
    frReloadGL();
}

sdword saveMAIN_WindowWidth;
sdword saveMAIN_WindowHeight;
sdword saveMAIN_WindowDepth;

/*-----------------------------------------------------------------------------
    Name        : mainSaveRender
    Description : save current renderer info in case a mode switch doesn't work
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainSaveRender(void)
{
    saveMAIN_WindowWidth  = MAIN_WindowWidth;
    saveMAIN_WindowHeight = MAIN_WindowHeight;
    saveMAIN_WindowDepth  = MAIN_WindowDepth;
}

void mainSetupSoftware(void)
{
    mainWindowWidth  = MAIN_WindowWidth;
    mainWindowHeight = MAIN_WindowHeight;
    mainWindowDepth  = MAIN_WindowDepth;

    opDeviceIndex = -1;
}

/*-----------------------------------------------------------------------------
    Name        : mainRestoreSoftware
    Description : load 640x480@16, rGL+software rendering system
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainRestoreSoftware(void)
{
    mainSetupSoftware();

    mainRescaleMainWindow();

    bMustFree = FALSE;
    if (!mainLoadParticularRGL("sw", ""))
    {
        SDL_Event e;
/*
        MessageBox(NULL,
                   "couldn't initialize default rendering system",
                   windowTitle, MB_APPLMODAL | MB_OK);
*/
        fprintf(stderr, "Fatal Error: Couldn't initialize default rendering system.\n");
        e.user.type = SDL_USEREVENT;
        e.user.code = CID_ExitError;
        SDL_PushEvent(&e);
    }
    bMustFree = TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : mainRestoreRender
    Description : restore saved rendering system (mainSaveRender())
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainRestoreRender(void)
{
    mainWindowWidth  = MAIN_WindowWidth  = saveMAIN_WindowWidth;
    mainWindowHeight = MAIN_WindowHeight = saveMAIN_WindowHeight;
    mainWindowDepth  = MAIN_WindowDepth  = saveMAIN_WindowDepth;

    mainRescaleMainWindow();

    bMustFree = FALSE;
    if (!mainLoadGL(NULL))
    {
        //couldn't restore, try basic software
        mainRestoreSoftware();
    }
    bMustFree = TRUE;

    feRenderEverything = TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : mainShutdownRenderer
    Description : shutdown the existing renderer
    Inputs      :
    Outputs     :
    Return      : TRUE or FALSE
----------------------------------------------------------------------------*/
bool32 mainShutdownRenderer(void)
{
    dbgMessage("mainShutdownRenderer");

    mainCloseRender();
    mainShutdownGL();
    mainFreeLibraries();

    return TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : mainLoadGL
    Description : close existing renderer, startup a GL
    Inputs      : data - possible name of GL .DLL
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
bool32 mainLoadGL(char* data)
{
    dbgMessage("-- load OpenGL --");

    if (bMustFree)
    {
        mainCloseRender();
        mainShutdownGL();
        mainFreeLibraries();
    }

    if (!mainStartupGL(data))
    {
        return FALSE;
    }

    mainOpenRender();

    lodScaleFactor = 1.0f;
    alodStartup();

    return TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : mainLoadParticularRGL
    Description : close existing render, startup rGL w/ specified device
    Inputs      : device - device name {sw, fx}
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
bool32 mainLoadParticularRGL(char* device, char* data)
{
    dbgMessagef("-- load rGL device %s --", device);

    if (bMustFree)
    {
        mainCloseRender();
        mainShutdownGL();
        mainFreeLibraries();
    }

    if (!mainStartupParticularRGL(device, data))
    {
        return FALSE;
    }

    mainOpenRender();

    lodScaleFactor = 1.0f;
    alodStartup();

    mainReinitRenderer = 2;

    return TRUE;
}

/*-----------------------------------------------------------------------------
    Name        : keyLanguageTranslate
    Description : This function translates the virtual key into the ASCII character.
    Inputs      : keysym
    Outputs     : converted character
    Return      : Uh-huh
----------------------------------------------------------------------------*/
udword keyLanguageTranslate(udword wParam)
{
    switch (strCurKeyboardLanguage)
    {
        case languageEnglish:
            return(wParam);
        break;
        case languageFrench:
            if (wParam < KEY_TOTAL_KEYS)
                return(keyFrenchToEnglish(wParam));
            else
                return(0);
        break;
        case languageGerman:
            if (wParam < KEY_TOTAL_KEYS)
                return(keyGermanToEnglish(wParam));
            else
                return(0);
        break;
        case languageSpanish:
            if (wParam < KEY_TOTAL_KEYS)
                return(keySpanishToEnglish(wParam));
            else
                return(0);
        break;
        case languageItalian:
            if (wParam < KEY_TOTAL_KEYS)
                return(keyItalianToEnglish(wParam));
            else
                return(0);
        break;
    }

    return wParam;
/*    char   buff[256], trankey[2];
    sdword i,ret;

    for (i=0;i<256;i++) buff[i] = 0;

    ret = ToAscii(wParam, 0, buff, (uword *)trankey, 0);

    if (ret==0)
    {
        return((udword)wParam);
    }
    else if (ret==1)
    {
        if ((trankey[0] >= 'a') && (trankey[0] <= 'z'))
        {
            trankey[0]-='a'-'A';
        }
        return ((udword)((ubyte)trankey[0]));
    }

    return (0);*/
}

/*-----------------------------------------------------------------------------
    Name        : HandleEvent
    Description : SDL event handling for the application
    Inputs      : pEvent - Pointer to the event to handle
----------------------------------------------------------------------------*/
#ifdef __ANDROID__
/* --- Touch (multi-finger) gestures --------------------------------------
   One finger keeps SDL's default mouse emulation (select / band-box / UI).
   Two fingers drive the camera: drag = orbit (synthesised right-mouse hold
   plus the finger-0 motion the engine already tracks), pinch = zoom (mapped
   to the mouse FLYWHEEL the camera uses). */
static int          gokTouchCount = 0;
static bool32       gokTouchCamera = FALSE;
static Uint32       gokFinger0DownMs = 0;
static float        gokFinger0DownX = 0.0f;
static float        gokFinger0DownY = 0.0f;
static bool32       gokLongPressFired = FALSE;
static bool32       gokFinger0LmbDown = FALSE;  /* LMB held for a drag-band-select */
static bool32       gokMenuPointer    = FALSE;  /* TRUE while a menu touch holds LMB (direct-pointer mode) */
static sdword       gokTrackX = 0;              /* authoritative trackpad cursor pos (immune to engine drift) */
static sdword       gokTrackY = 0;
static bool32       gokAtkMode        = FALSE;  /* set from Java via nativeSetAtkMode */
static bool32       gokAtkBandHeld    = FALSE;  /* TRUE while CTRL+SHIFT held for band-attack */
static sdword       gokAtkReleaseDelay = 0;     /* frames remaining before releasing CTRL+SHIFT */
static volatile sdword gokModReleaseDelay = 0;     /* frames remaining before releasing gokModHeld  */
static volatile SDL_Scancode gokModHeld = SDL_SCANCODE_UNKNOWN;  /* modifier an overlay command is holding */
static volatile bool32 gokMoveRequest  = FALSE; /* "Move" tapped: raise the movement disk next frame */
static float        gokLastFingerX = 0.0f;      /* for trackpad-mode (menu) deltas  */
static float        gokLastFingerY = 0.0f;
static float        gokAccumX = 0.0f;           /* sub-pixel trackpad accumulator   */
static float        gokAccumY = 0.0f;
static sdword       gokCursorAtDownX = 0;       /* cursor pos when finger landed   */
static sdword       gokCursorAtDownY = 0;       /* (band-select anchor in-game)    */
static int          gokGestureMode = 0;   /* 0 = undecided, 1 = orbit, 2 = zoom */
static float        gokStartDist = 0.0f;  /* anchor the mode is judged from; re-armed */
static float        gokStartCenX = 0.0f;  /* whenever the gesture hands over to the   */
static float        gokStartCenY = 0.0f;  /* other mode                               */
/* ---- Touch feel ---------------------------------------------------------
   Everything governing how hard the glass pushes back, in one place. The gains
   say how far a movement carries, the thresholds how much of one it takes
   before anything happens at all -- raise the first pair and lower the second
   for a screen that reacts sooner and travels further.

   The two-finger orbit takes integer camMouseX/Y, so the fractional part of
   every event is carried in an accumulator rather than truncated away (which
   used to swallow slow drags whole), and the drag speed is tracked so letting
   go hands the motion over to a short glide. */
#define GOK_PTR_BASE        0.45f   /* cursor travel per finger px at a crawl        */
#define GOK_PTR_ACCEL       0.10f   /* how quickly that ramps with finger speed      */
#define GOK_ORBIT_GAIN      0.85f   /* finger px -> camera delta                     */
#define GOK_ZOOM_GAIN       1.35f   /* pinch ratio amplification (1.0 = 1:1 with the fingers) */
#define GOK_GESTURE_COMMIT  0.008f  /* fraction of the width before orbit/zoom engages */
#define GOK_GLIDE_STALE_MS  90      /* gap that counts as "the drag stopped"         */
#define GOK_GLIDE_MIN       0.35f   /* camMouse units/frame below which we don't glide */
#define GOK_GLIDE_DECAY     0.92f   /* per frame; ~0.7s of coast from a hard flick   */
#define GOK_GLIDE_MS_FRAME  16.7f   /* px/ms -> px/frame                             */
static float        gokOrbitAccumX = 0.0f;  /* sub-pixel carry for camMouseX/Y       */
static float        gokOrbitAccumY = 0.0f;
static float        gokOrbitVelX = 0.0f;    /* smoothed drag speed, centroid px/ms   */
static float        gokOrbitVelY = 0.0f;
static Uint32       gokOrbitLastMs = 0;
static float        gokGlideX = 0.0f;       /* live glide, camMouse units per frame  */
static float        gokGlideY = 0.0f;
/* Press-and-hold on the battle view opens the order wheel at the cursor. Held
   long enough without travelling, with ships selected and nothing else claiming
   the finger. */
#define GOK_HOLD_MS         380     /* hold before the wheel opens; stays clear of the
                                       300ms tap window so a slow tap isn't an order */
#define GOK_HOLD_SLOP       0.010f  /* fraction of the screen width the finger may drift */
static bool32       gokWheelOpen = FALSE;   /* TRUE while the order wheel is up      */
static float        gokPinchPrevDist = 0.0f;
static float        gokCentroidPrevX = 0.0f;
static float        gokCentroidPrevY = 0.0f;
static float        gokFingerX[2] = { 0.0f, 0.0f };
static float        gokFingerY[2] = { 0.0f, 0.0f };
static SDL_FingerID gokFingerId[2] = { 0, 0 };
static bool32       gokPanActive = FALSE;        /* TRUE while 3 fingers pan the camera */
static float        gokPanPrevX = 0.0f;          /* previous 3-finger centroid (px)     */
static float        gokPanPrevY = 0.0f;
static int          gokTapCount = 0;             /* consecutive quick single-finger taps */
static Uint32       gokLastTapMs = 0;            /* timestamp of the previous tap         */
static float        gokLastTapX = 0.0f;          /* normalized pos of the previous tap    */
static float        gokLastTapY = 0.0f;

/* Translate the viewpoint across space by a screen-pixel delta (Game side,
   src/Game/CameraCommand.c). real32 == float. */
extern void gokCameraPanScreen(float dxPixels, float dyPixels);
/* Pinch-zoom the camera distance continuously, and rotate it directly (used by
   the post-release glide). Both in src/Game/CameraCommand.c. */
extern void gokCameraZoomPinch(float factor);
extern void gokCameraOrbitDelta(float camDX, float camDY);
/* Focus the camera on the current ship selection (triple-tap; src/SDL/mainrgn.c). */
extern void gokCameraFocusSelection(void);

/* Centroid (in screen pixels) of all fingers currently down on the device.
   Returns the finger count. Used for the 3-finger pan so it is robust to which
   physical fingers are tracked in the 2-slot orbit arrays. */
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

extern sdword feMenuLevel;  /* >0 when a front-end menu is on top */
extern sdword feStackIndex; /* >0 when a front-end screen/dialog is on the stack
                               (incl. the in-game ESC "Game Options" menu) */
extern bool32 gameIsRunning;  /* TRUE only inside an active mission           */

/* TRUE when a menu/dialog is up (or no mission running): the on-screen overlay
   is hidden and touch acts as a direct pointer. FALSE only during live
   gameplay with nothing layered on top. */
#define GOK_IN_GAMEPLAY() (gameIsRunning && feMenuLevel == 0 && feStackIndex == 0)
extern sdword piePointSpecMode;  /* 0=PSM_Idle. Non-zero = movement disk up. */
#define GOK_PSM_IDLE 0           /* mirrors PSM_Idle from PiePlate.h         */

static float gokPinchDistance(void)
{
    float dx = (gokFingerX[0] - gokFingerX[1]) * (float)MAIN_WindowWidth;
    float dy = (gokFingerY[0] - gokFingerY[1]) * (float)MAIN_WindowHeight;
    return SDL_sqrtf(dx * dx + dy * dy);
}

/* ---- On-screen control overlay (Java side: HomeworldActivity.java) -------
   The overlay's buttons (the quick bar and the slide-out command panel) call
   these JNI entries on tap-down/up. We just push the equivalent SDL event so
   the engine treats it the same as a physical key or mouse-button. */
#include <jni.h>

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeInjectSDLMouseButton(
    JNIEnv *env, jobject obj, jint sdlBtn, jboolean down)
{
    SDL_Event ev;
    int x = 0, y = 0;
    (void)env; (void)obj;
    SDL_GetMouseState(&x, &y);
    SDL_zero(ev);
    ev.type            = down ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP;
    ev.button.state    = down ? SDL_PRESSED : SDL_RELEASED;
    ev.button.button   = (Uint8)sdlBtn;
    ev.button.clicks   = 1;
    ev.button.x        = x;
    ev.button.y        = y;
    SDL_PushEvent(&ev);
}

/* "Move" overlay button: bring up Homeworld's movement disk for the current
   selection (same path the keyboard "Move" command uses). Only flags the
   request here -- mrMoveShips walks the selection and the region state, so it
   has to run on the game thread; gokAtkPerFrame picks the flag up on the next
   frame. */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeMoveShips(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokMoveRequest = TRUE;
}

/* "Atk" overlay button: force-attack at the current cursor — what Homeworld
   does for Ctrl+Shift+left-click on an enemy (mainrgn.c:3471). Pushes the
   sequence as SDL events so the engine's normal HandleEvent processes them on
   the game thread (calling mouseLClick directly from the JNI/UI thread is a
   race against the game loop). */
static void gokPushKey(SDL_Scancode sc, SDL_Keycode key, int isDown)
{
    SDL_Event ev;
    SDL_zero(ev);
    ev.type            = isDown ? SDL_KEYDOWN : SDL_KEYUP;
    ev.key.state       = isDown ? SDL_PRESSED : SDL_RELEASED;
    ev.key.repeat      = 0;
    ev.key.keysym.sym  = key;
    ev.key.keysym.scancode = sc;
    SDL_PushEvent(&ev);
}

static void gokPushMouseButton(Uint8 btn, int isDown)
{
    SDL_Event ev;
    int x = 0, y = 0;
    SDL_GetMouseState(&x, &y);
    SDL_zero(ev);
    ev.type           = isDown ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP;
    ev.button.state   = isDown ? SDL_PRESSED : SDL_RELEASED;
    ev.button.button  = btn;
    ev.button.clicks  = 1;
    ev.button.x       = x;
    ev.button.y       = y;
    SDL_PushEvent(&ev);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeForceAttack(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokPushKey(SDL_SCANCODE_LCTRL,  SDLK_LCTRL,  1);
    gokPushKey(SDL_SCANCODE_LSHIFT, SDLK_LSHIFT, 1);
    gokPushMouseButton(SDL_BUTTON_LEFT, 1);
    gokPushMouseButton(SDL_BUTTON_LEFT, 0);
    gokPushKey(SDL_SCANCODE_LSHIFT, SDLK_LSHIFT, 0);
    gokPushKey(SDL_SCANCODE_LCTRL,  SDLK_LCTRL,  0);
    mouseCursorShow();
    mouseClipToRect(NULL);
}

JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetAtkMode(
    JNIEnv *env, jobject obj, jboolean on)
{
    (void)env; (void)obj;
    gokAtkMode = on ? TRUE : FALSE;
}

/* Inject a key identified by its SDL SCANCODE. The engine's command table
   (src/Game/KeyBindings.c) is written directly in terms of SDL scancodes
   (src/Game/Key.h), so the overlay's non-ASCII commands -- HOME (mothership),
   CAPSLOCK (tactical overlay), [ / ] (cycle tactics), ` (cancel orders) --
   are pushed as scancodes instead of going through a keycode->scancode lookup
   that depends on the host keyboard layout. */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeInjectSDLScancode(
    JNIEnv *env, jobject obj, jint scancode, jboolean down)
{
    (void)env; (void)obj;
    gokPushKey((SDL_Scancode)scancode,
               SDL_GetKeyFromScancode((SDL_Scancode)scancode),
               down ? 1 : 0);
}

/* Inject MODIFIER+key as one command -- CTRL+digit to assign a hot-key group
   (mainrgn.c:1726), SHIFT+` to clear the selection. The key is dispatched by
   the region pass LATER in the frame that consumed the event, and that pass
   reads keyIsHit(CONTROLKEY)/keyIsHit(SHIFTKEY) live -- so releasing the
   modifier right behind the key (as a plain event burst would) loses it, and
   e.g. a group assign degrades into a group *select*. Hold the modifier and
   release it a few frames later instead, the same deferred-release trick the
   band-attack uses. */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeInjectModifiedKey(
    JNIEnv *env, jobject obj, jint modScancode, jint scancode)
{
    SDL_Scancode mod = (SDL_Scancode)modScancode;
    SDL_Scancode sc  = (SDL_Scancode)scancode;
    (void)env; (void)obj;
    gokPushKey(mod, SDL_GetKeyFromScancode(mod), 1);
    gokPushKey(sc,  SDL_GetKeyFromScancode(sc),  1);
    gokPushKey(sc,  SDL_GetKeyFromScancode(sc),  0);
    gokModHeld         = mod;
    gokModReleaseDelay = 6;
}

/* Ask the Java side to put the order wheel on screen at (x,y) in surface
   pixels. Runs on the game thread, which SDL has already attached to the VM;
   HomeworldActivity.gokShowOrderWheel hops to the UI thread itself. */
static void gokShowOrderWheel(sdword x, sdword y)
{
    JNIEnv  *env = (JNIEnv *)SDL_AndroidGetJNIEnv();
    jobject  activity;
    jclass   clazz;
    jmethodID mid;

    if (env == NULL)
    {
        return;
    }
    activity = (jobject)SDL_AndroidGetActivity();
    if (activity == NULL)
    {
        return;
    }
    clazz = (*env)->GetObjectClass(env, activity);
    mid   = (*env)->GetMethodID(env, clazz, "gokShowOrderWheel", "(II)V");
    if (mid != NULL)
    {
        (*env)->CallVoidMethod(env, activity, mid, (jint)x, (jint)y);
    }
    else
    {
        (*env)->ExceptionClear(env);   /* no such method: don't poison the thread */
    }
    (*env)->DeleteLocalRef(env, clazz);
    (*env)->DeleteLocalRef(env, activity);
}

/* The wheel closed (dismissed, or an order was picked): let the touch layer
   treat the glass as gameplay again. */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeOrderWheelClosed(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    gokWheelOpen = FALSE;
}

/* True when NOT in live gameplay (no mission running, or a front-end menu is
   layered on top). Polled by the Java overlay so the on-screen control buttons
   are shown only in-game and hidden in menus (where they just clutter/overlap
   the menu and aren't needed -- menus are tapped directly, see FINGERUP). */
JNIEXPORT jboolean JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeIsInMenu(JNIEnv *env, jobject obj)
{
    (void)env; (void)obj;
    return GOK_IN_GAMEPLAY() ? JNI_FALSE : JNI_TRUE;
}

/* Called every frame from render.c rndFlush(). After a band-attack drag the
   engine needs a couple of frames with CTRL still held so its RPE_ReleaseLeft
   dispatch sees the modifier and takes the CTRL-bandbox attack branch. Same
   for an overlay MODIFIER+key command (nativeInjectModifiedKey), and it is
   where the deferred "Move" request is turned into a movement disk. */
void gokAtkPerFrame(void)
{
    if (gokAtkReleaseDelay > 0)
    {
        gokAtkReleaseDelay--;
        if (gokAtkReleaseDelay == 0 && gokAtkBandHeld)
        {
            keyPressUp(CONTROLKEY);
            gokAtkBandHeld = FALSE;
        }
    }
    if (gokModReleaseDelay > 0)
    {
        gokModReleaseDelay--;
        if (gokModReleaseDelay == 0)
        {
            /* Leave CTRL alone if a band-attack drag is holding it: that path
               releases it itself once the engine has seen the drag out. */
            if (!(gokModHeld == SDL_SCANCODE_LCTRL && gokAtkBandHeld))
            {
                keyPressUp(gokModHeld);
            }
            gokModHeld = SDL_SCANCODE_UNKNOWN;
        }
    }
    if (gokTouchCount == 1 && !gokLongPressFired && !gokFinger0LmbDown &&
        !gokMenuPointer && !gokWheelOpen && !mouseDisabled && GOK_IN_GAMEPLAY() &&
        piePointSpecMode == GOK_PSM_IDLE && selSelected.numShips > 0 &&
        (SDL_GetTicks() - gokFinger0DownMs) >= GOK_HOLD_MS)
    {
        /* Press and hold on the battle view: snap the cursor under the finger
           and open the order wheel there. Gameplay is otherwise trackpad-style
           -- the cursor trails the finger from wherever it already was, which
           is what makes fine aiming possible -- so cursor and finger sit in
           different places. Opening the wheel at the cursor would be correct
           (that is where the orders land) but would make the player reach
           across the screen for it; opening it at the finger without moving the
           cursor would aim "attack here" somewhere they aren't pointing.
           Snapping first collapses the two: hold, and the fleet is ordered
           where your thumb is, with the ring around it.

           Checked per frame rather than on a touch event because a finger
           holding still generates no events at all. The band-select drag has a
           smaller travel threshold, so by the time it engages gokFinger0LmbDown
           is set and we never get here: a drag selects, a hold orders, and they
           cannot both win. */
        float hx = (gokLastFingerX - gokFinger0DownX) * (float)MAIN_WindowWidth;
        float hy = (gokLastFingerY - gokFinger0DownY) * (float)MAIN_WindowHeight;
        if (gokLastFingerX >= 0.0f &&
            SDL_sqrtf(hx * hx + hy * hy) <= GOK_HOLD_SLOP * (float)MAIN_WindowWidth)
        {
            sdword wx = (sdword)(gokLastFingerX * (float)MAIN_WindowWidth);
            sdword wy = (sdword)(gokLastFingerY * (float)MAIN_WindowHeight);
            if (wx < 0) wx = 0;
            if (wy < 0) wy = 0;
            if (wx > MAIN_WindowWidth  - 1) wx = MAIN_WindowWidth  - 1;
            if (wy > MAIN_WindowHeight - 1) wy = MAIN_WindowHeight - 1;

            mousePositionSet(wx, wy);
            gokTrackX = wx;             /* keep the trackpad's own idea of the */
            gokTrackY = wy;             /* cursor in step with the snap        */
            mouseCursorShow();
            mouseClipToRect(NULL);

            gokLongPressFired = TRUE;   /* also keeps the release from counting as a tap */
            gokWheelOpen      = TRUE;
            gokShowOrderWheel(wx, wy);
        }
    }
    if (gokGlideX != 0.0f || gokGlideY != 0.0f)
    {
        /* Coast the two-finger orbit after the fingers are gone. camMouseX/Y
           can't carry this -- Camera.c only reads them while the right mouse
           button is held, and it was released with the gesture -- so the
           rotation goes straight to the camera at the same scale. */
        if (GOK_IN_GAMEPLAY())
        {
            gokCameraOrbitDelta(gokGlideX, gokGlideY);
        }
        gokGlideX *= GOK_GLIDE_DECAY;
        gokGlideY *= GOK_GLIDE_DECAY;
        if (SDL_sqrtf(gokGlideX * gokGlideX + gokGlideY * gokGlideY) < GOK_GLIDE_MIN)
        {
            gokGlideX = 0.0f;
            gokGlideY = 0.0f;
        }
    }
    if (gokMoveRequest)
    {
        /* Forces the input state idle first because mrMoveShips bails out
           while a select/camera hold is active. No-op if nothing is selected. */
        gokMoveRequest = FALSE;
        mrHoldLeft  = mrNULL;
        mrHoldRight = mrNULL;
        mrMoveShips(NULL, NULL);
    }
}

#endif

// Touch/Android soft-keyboard bridge (implemented in src/Game/UIControls.c):
// feed on-screen-keyboard text into the focused field, and keep the keyboard
// shown/hidden in sync with text-entry focus.
extern void uicTextEntrySoftKeyboardInput(const char *utf8);
extern void uicTextEntrySyncSoftKeyboard(void);

void HandleEvent(SDL_Event const* pEvent) {
    extern bool32 utilPlayingIntro;

    /* Mouse button press times for double-click support. */
    static Uint32 mbDownTime[3] = { 0, 0, 0 };
    static Uint8 mbDouble[3] = { 0, 0, 0 };

    dbgAssertOrIgnore(pEvent);

#if MAIN_PRINT_MESSAGES
    dbgMessagef("Event type = 0x%hhx", pEvent->type);
#endif //MAIN_PRINT_MESSAGES

    switch (pEvent->type)
    {
#ifdef __ANDROID__
        case SDL_FINGERDOWN:
            gokGlideX = 0.0f;                /* touching the glass stops a glide dead */
            gokGlideY = 0.0f;
            if (gokTouchCount < 2)
            {
                gokFingerId[gokTouchCount] = pEvent->tfinger.fingerId;
                gokFingerX[gokTouchCount]  = pEvent->tfinger.x;
                gokFingerY[gokTouchCount]  = pEvent->tfinger.y;
            }
            gokTouchCount++;
            if (gokTouchCount == 1)
            {
                gokFinger0DownMs  = SDL_GetTicks();
                gokFinger0DownX   = pEvent->tfinger.x;
                gokFinger0DownY   = pEvent->tfinger.y;
                gokLastFingerX    = pEvent->tfinger.x;
                gokLastFingerY    = pEvent->tfinger.y;
                gokAccumX         = 0.0f;
                gokAccumY         = 0.0f;
                gokCursorAtDownX  = mouseCursorX();
                gokCursorAtDownY  = mouseCursorY();
                gokTrackX         = mouseCursorX();   /* sync authoritative pos to the real cursor */
                gokTrackY         = mouseCursorY();
                gokLongPressFired = FALSE;
                gokFinger0LmbDown = FALSE;
                gokMenuPointer    = FALSE;
                /* In a menu/front-end (incl. the in-game ESC "Game Options"
                   dialog, which leaves gameIsRunning TRUE but pushes a screen ->
                   feStackIndex>0): DIRECT-POINTER touch. Jump the cursor straight
                   to the finger and press LMB now, so tapping a menu item presses
                   it directly (release on FINGERUP -> a real click across frames).
                   In-game we keep trackpad behaviour (no jump) for precise aiming;
                   a drag there still band-selects. */
                if (!GOK_IN_GAMEPLAY() && !mouseDisabled)
                {
                    sdword cx = (sdword)(pEvent->tfinger.x * (float)MAIN_WindowWidth);
                    sdword cy = (sdword)(pEvent->tfinger.y * (float)MAIN_WindowHeight);
                    if (cx < 0) cx = 0; if (cy < 0) cy = 0;
                    if (cx > MAIN_WindowWidth  - 1) cx = MAIN_WindowWidth  - 1;
                    if (cy > MAIN_WindowHeight - 1) cy = MAIN_WindowHeight - 1;
                    mousePositionSet(cx, cy);
                    mouseCursorShow();
                    mouseClipToRect(NULL);
                    mouseLClick();
                    keyPressDown(LMOUSE_BUTTON);
                    gokMenuPointer = TRUE;
                }
            }
            if (gokTouchCount == 2 && !mouseDisabled)
            {
                gokLongPressFired = TRUE;        /* two fingers -> not a long-press  */
                keyPressUp(LMOUSE_BUTTON);       /* cancel any single-finger select  */
                gokFinger0LmbDown = FALSE;
                gokMenuPointer    = FALSE;       /* cancel a menu tap if 2nd finger lands */
                keyPressDown(RMOUSE_BUTTON);     /* enter camera orbit/zoom mode     */
                gokTouchCamera = TRUE;
                gokGestureMode = 0;
                gokPinchPrevDist = gokPinchDistance();
                gokCentroidPrevX = (gokFingerX[0] + gokFingerX[1]) * 0.5f * (float)MAIN_WindowWidth;
                gokCentroidPrevY = (gokFingerY[0] + gokFingerY[1]) * 0.5f * (float)MAIN_WindowHeight;
                gokStartDist = gokPinchPrevDist;
                gokStartCenX = gokCentroidPrevX;
                gokStartCenY = gokCentroidPrevY;
                gokOrbitAccumX = 0.0f;
                gokOrbitAccumY = 0.0f;
                gokOrbitVelX   = 0.0f;
                gokOrbitVelY   = 0.0f;
                gokOrbitLastMs = SDL_GetTicks();
            }
            if (gokTouchCount == 3 && !mouseDisabled && gameIsRunning)
            {
                /* Third finger: switch from 2-finger orbit/zoom to PAN (slide the
                   viewpoint across space). Anchor at the current finger centroid;
                   the orbit/zoom path is gated to exactly two fingers, and the
                   held RMB is harmless until released on the drop below 2. */
                float cx, cy;
                if (gokTouchCentroid(pEvent->tfinger.touchId, &cx, &cy) >= 3)
                {
                    gokPanPrevX    = cx;
                    gokPanPrevY    = cy;
                    gokPanActive   = TRUE;
                    gokGestureMode = 0;   /* drop any in-progress orbit/zoom classification */
                }
            }
            break;

        case SDL_FINGERMOTION:
            for (int gi = 0; gi < 2 && gi < gokTouchCount; gi++)
            {
                if (gokFingerId[gi] == pEvent->tfinger.fingerId)
                {
                    gokFingerX[gi] = pEvent->tfinger.x;
                    gokFingerY[gi] = pEvent->tfinger.y;
                }
            }
            /* Trackpad cursor in BOTH menu and game (cursor moves by finger delta;
               no jump on a new touch). In-game, once the finger has drifted past
               the tap threshold, anchor a band-select LMB-down at the cursor's
               position when the finger landed, then keep tracking. */
            if (gokTouchCount == 1 && !mouseDisabled && !gokWheelOpen)
            {
                if (gokMenuPointer)
                {
                    /* Menu direct-pointer: cursor follows the finger absolutely
                       (LMB held since FINGERDOWN), so you can slide onto an item
                       and release to click it. Skips the in-game trackpad path. */
                    sdword mcx = (sdword)(pEvent->tfinger.x * (float)MAIN_WindowWidth);
                    sdword mcy = (sdword)(pEvent->tfinger.y * (float)MAIN_WindowHeight);
                    if (mcx < 0) mcx = 0; if (mcy < 0) mcy = 0;
                    if (mcx > MAIN_WindowWidth  - 1) mcx = MAIN_WindowWidth  - 1;
                    if (mcy > MAIN_WindowHeight - 1) mcy = MAIN_WindowHeight - 1;
                    mousePositionSet(mcx, mcy);
                    mouseCursorShow();
                    mouseClipToRect(NULL);
                    break;
                }
                /* Re-anchor after a 2->1 finger transition (sentinel set on
                   FINGERUP): use this event's position as the new reference so
                   we don't jump the cursor by a huge stale-finger delta. */
                if (gokLastFingerX < 0.0f)
                {
                    gokLastFingerX = pEvent->tfinger.x;
                    gokLastFingerY = pEvent->tfinger.y;
                    gokAccumX = 0.0f;
                    gokAccumY = 0.0f;
                    gokTrackX = mouseCursorX();   /* resync after camera gesture */
                    gokTrackY = mouseCursorY();
                }

                float dxe = (pEvent->tfinger.x - gokLastFingerX) * (float)MAIN_WindowWidth;
                float dye = (pEvent->tfinger.y - gokLastFingerY) * (float)MAIN_WindowHeight;

                /* Pointer-acceleration curve. The base stays under 1:1 so a slow
                   drag is finer than the finger and small corrections are
                   possible at all; the slope carries fast swipes across the
                   screen. mag = per-event finger delta (logical px). Lower the
                   base for finer control, raise the slope for quicker swipes;
                   both live with the rest of the feel constants above. */
                float mag   = SDL_sqrtf(dxe * dxe + dye * dye);
                float scale = GOK_PTR_BASE + mag * GOK_PTR_ACCEL;
                dxe *= scale;
                dye *= scale;

                /* Sub-pixel accumulator: don't lose tiny finger drifts to int
                   truncation. */
                gokAccumX += dxe;
                gokAccumY += dye;
                sdword stepX = (sdword)gokAccumX;
                sdword stepY = (sdword)gokAccumY;
                gokAccumX -= (float)stepX;
                gokAccumY -= (float)stepY;
                /* Drive the cursor from OUR OWN tracked position, not the engine's
                   live mouseCursorX/Y. During a band-select near a screen edge the
                   engine auto-scrolls and drags its cursor sideways on its own; if
                   we based the next step on that, a finger moving right could make
                   the cursor crawl left. Tracking authoritatively keeps 1 finger
                   move == 1 cursor move in the same direction. */
                sdword newX = gokTrackX + stepX;
                sdword newY = gokTrackY + stepY;
                /* Clamp to screen so a flick can't push the cursor off the
                   visible area (invisible cursor = ATK aiming at nothing). */
                if (newX < 0) newX = 0;
                if (newY < 0) newY = 0;
                if (newX > MAIN_WindowWidth  - 1) newX = MAIN_WindowWidth  - 1;
                if (newY > MAIN_WindowHeight - 1) newY = MAIN_WindowHeight - 1;
                gokTrackX = newX;
                gokTrackY = newY;

                if (gameIsRunning && feMenuLevel == 0 && !gokFinger0LmbDown
                    && piePointSpecMode == GOK_PSM_IDLE)
                {
                    /* Skip the band-select LMB-press while the movement disk is
                       up (M). With the disk up, the engine's RPE_PressLeft is a
                       no-op anyway, but our drag still draws the select-rect
                       overlay and mrSelectHold runs selRectDrag every frame,
                       which would highlight friendlies inside the rect. Letting
                       the cursor just track the finger keeps the M flow clean;
                       on FINGERUP we synth a press+release to issue the move. */
                    float dxp = (pEvent->tfinger.x - gokFinger0DownX) * (float)MAIN_WindowWidth;
                    float dyp = (pEvent->tfinger.y - gokFinger0DownY) * (float)MAIN_WindowHeight;
                    if (SDL_sqrtf(dxp * dxp + dyp * dyp) > 0.01f * (float)MAIN_WindowWidth)
                    {
                        /* Jump to band-select anchor, press LMB, then below the
                           cursor warps to newX/newY so the engine sees a drag
                           from the anchor to the current trackpad position. */
                        mousePositionSet(gokCursorAtDownX, gokCursorAtDownY);
                        if (gokAtkMode)
                        {
                            /* CTRL only (no SHIFT): the engine's CTRL-bandbox
                               release branch uses MakeTargetsOnlyNonForceAttackTargets
                               to drop friendlies from the target list. CTRL+SHIFT
                               would force-attack everything in the rect including
                               our own ships -- not what the user wants. */
                            keyPressDown(CONTROLKEY);
                            gokAtkBandHeld = TRUE;
                        }
                        mouseLClick();
                        keyPressDown(LMOUSE_BUTTON);
                        gokFinger0LmbDown = TRUE;
                        gokLongPressFired = TRUE;
                    }
                }

                mousePositionSet(newX, newY);
                /* The engine auto-hides the cursor and sometimes clips it to a
                   view rect (e.g. Sensor Manager). On finger motion: always show
                   the cursor and clear any stale clip so trackpad movement isn't
                   confined to a small region. */
                mouseCursorShow();
                mouseClipToRect(NULL);

                gokLastFingerX = pEvent->tfinger.x;
                gokLastFingerY = pEvent->tfinger.y;
            }
            if (gokTouchCamera && gokTouchCount == 2 && !mouseDisabled)
            {
                float dist   = gokPinchDistance();
                float cenX   = (gokFingerX[0] + gokFingerX[1]) * 0.5f * (float)MAIN_WindowWidth;
                float cenY   = (gokFingerY[0] + gokFingerY[1]) * 0.5f * (float)MAIN_WindowHeight;
                float commit = GOK_GESTURE_COMMIT * (float)MAIN_WindowWidth;  /* net px before a mode commits */
                float panX   = cenX - gokCentroidPrevX;
                float panY   = cenY - gokCentroidPrevY;

                /* Classify by the NET change from the gesture ANCHOR: a parallel two-finger
                   drag barely changes the finger spacing but moves the centroid, while a
                   pinch barely moves the centroid but changes spacing. (Per-event sums were
                   fooled because each touch event moves only ONE finger, which by itself
                   alters the apparent spacing even during a pure drag.)

                   The anchor is re-armed whenever the mode is decided, so a gesture is no
                   longer locked into whatever it started as: keep the fingers down, start
                   pinching mid-orbit, and once the spacing has clearly outrun the centroid
                   the gesture hands over to zoom (and back). Re-deciding needs the loser to
                   beat the winner by a margin, so the live mode doesn't flicker on noise. */
                {
                    float distFromAnchor = SDL_fabsf(dist - gokStartDist);
                    float panFromAnchor  = SDL_sqrtf((cenX - gokStartCenX) * (cenX - gokStartCenX) +
                                                     (cenY - gokStartCenY) * (cenY - gokStartCenY));
                    int   want = gokGestureMode;

                    if (gokGestureMode == 0)
                    {
                        if (distFromAnchor > commit || panFromAnchor > commit)
                            want = (distFromAnchor > panFromAnchor) ? 2 : 1;
                    }
                    else if (gokGestureMode == 1 && distFromAnchor > commit &&
                             distFromAnchor > panFromAnchor * 2.0f)
                    {
                        want = 2;                          /* orbit -> zoom  */
                    }
                    else if (gokGestureMode == 2 && panFromAnchor > commit &&
                             panFromAnchor > distFromAnchor * 2.0f)
                    {
                        want = 1;                          /* zoom -> orbit  */
                    }

                    if (want != gokGestureMode)
                    {
                        gokGestureMode = want;
                        gokStartDist   = dist;             /* re-arm the anchor so the next */
                        gokStartCenX   = cenX;             /* hand-over is judged from here */
                        gokStartCenY   = cenY;
                        gokOrbitAccumX = 0.0f;
                        gokOrbitAccumY = 0.0f;
                        gokOrbitVelX   = 0.0f;
                        gokOrbitVelY   = 0.0f;
                    }
                    else if (distFromAnchor > commit * 4.0f || panFromAnchor > commit * 4.0f)
                    {
                        /* Slide the anchor along a long gesture. Left where it was, the
                           winning measure would run away with the gesture -- after a
                           500px orbit drag, handing over to zoom would need 1000px of
                           pinch -- so both are judged over the last stretch only. The
                           mode and the drag-speed tracking are untouched: this is a
                           measuring reset, not a gesture restart. */
                        gokStartDist = dist;
                        gokStartCenX = cenX;
                        gokStartCenY = cenY;
                    }
                }

                if (gokGestureMode == 1)
                {
                    /* Orbit: feed the finger delta into the camera (RMB held -> Camera.c
                       consumes camMouseX/Y). camMouse* are integers, and the centroid moves
                       about HALF a finger delta per event, so truncating each event on its
                       own threw away most of a slow drag -- below ~2px of finger travel per
                       event the camera did not move at all. Accumulate in float and spend
                       only the whole part, keeping the remainder for the next event. */
                    gokOrbitAccumX -= panX * GOK_ORBIT_GAIN;
                    gokOrbitAccumY -= panY * GOK_ORBIT_GAIN;
                    {
                        sdword stepX = (sdword)gokOrbitAccumX;
                        sdword stepY = (sdword)gokOrbitAccumY;
                        gokOrbitAccumX -= (float)stepX;
                        gokOrbitAccumY -= (float)stepY;
                        camMouseX += stepX;
                        camMouseY += stepY;
                    }

                    /* Track the drag speed (px/ms, smoothed) so releasing the fingers can
                       hand the motion over to a glide instead of stopping dead. */
                    {
                        Uint32 nowMs = SDL_GetTicks();
                        Uint32 dtMs  = nowMs - gokOrbitLastMs;
                        if (dtMs > 0 && dtMs <= GOK_GLIDE_STALE_MS)
                        {
                            float a = 0.35f;               /* EMA weight of the new sample */
                            gokOrbitVelX = gokOrbitVelX * (1.0f - a) + (panX / (float)dtMs) * a;
                            gokOrbitVelY = gokOrbitVelY * (1.0f - a) + (panY / (float)dtMs) * a;
                        }
                        else if (dtMs > GOK_GLIDE_STALE_MS)
                        {
                            gokOrbitVelX = 0.0f;           /* the drag paused: no glide    */
                            gokOrbitVelY = 0.0f;
                        }
                        gokOrbitLastMs = nowMs;
                    }
                }
                else if (gokGestureMode == 2)
                {
                    /* Zoom by the RATIO the fingers changed, straight into the camera
                       distance. The old route synthesised mouse-wheel clicks, but the
                       engine latches those in a boolean it consumes once per frame
                       (Camera.c: wheel_up/wheel_down), so a fast pinch spent most of its
                       clicks on nothing and the zoom advanced in fixed chunks. */
                    if (dist > 1.0f && gokPinchPrevDist > 1.0f)
                    {
                        float ratio = gokPinchPrevDist / dist;   /* fingers apart -> zoom in */
                        if (ratio < 0.5f) ratio = 0.5f;          /* clamp a bad sample       */
                        if (ratio > 2.0f) ratio = 2.0f;
                        /* Amplify around 1.0 rather than scaling the ratio itself, so
                           "no change" stays no change. Applied per event and compounded,
                           this lands very close to ratio^GOK_ZOOM_GAIN overall. */
                        ratio = 1.0f + (ratio - 1.0f) * GOK_ZOOM_GAIN;
                        if (ratio < 0.5f) ratio = 0.5f;
                        gokCameraZoomPinch(ratio);
                    }
                }

                gokPinchPrevDist = dist;
                gokCentroidPrevX = cenX;
                gokCentroidPrevY = cenY;
            }
            if (gokPanActive && gokTouchCount >= 3 && !mouseDisabled && gameIsRunning)
            {
                /* Three (or more) fingers: pan the viewpoint by the change in the
                   finger centroid. Feeds the screen-pixel delta to the camera so
                   the scene slides under the fingers. */
                float cx, cy;
                if (gokTouchCentroid(pEvent->tfinger.touchId, &cx, &cy) >= 3)
                {
                    gokCameraPanScreen(cx - gokPanPrevX, cy - gokPanPrevY);
                    gokPanPrevX = cx;
                    gokPanPrevY = cy;
                }
            }
            break;

        case SDL_FINGERUP:
            if (gokTouchCount > 0) gokTouchCount--;
            if (gokPanActive && gokTouchCount < 3)
            {
                /* A finger lifted out of the 3-finger pan. If two remain, resume
                   orbit/zoom: re-bind the 2-finger tracking to whichever fingers
                   are still down and re-anchor the references so the view doesn't
                   jump on the next motion. */
                gokPanActive = FALSE;
                if (gokTouchCount == 2)
                {
                    SDL_Finger *f0 = SDL_GetTouchFinger(pEvent->tfinger.touchId, 0);
                    SDL_Finger *f1 = SDL_GetTouchFinger(pEvent->tfinger.touchId, 1);
                    if (f0 != NULL && f1 != NULL)
                    {
                        gokFingerId[0] = f0->id; gokFingerX[0] = f0->x; gokFingerY[0] = f0->y;
                        gokFingerId[1] = f1->id; gokFingerX[1] = f1->x; gokFingerY[1] = f1->y;
                        gokPinchPrevDist = gokPinchDistance();
                        gokCentroidPrevX = (gokFingerX[0] + gokFingerX[1]) * 0.5f * (float)MAIN_WindowWidth;
                        gokCentroidPrevY = (gokFingerY[0] + gokFingerY[1]) * 0.5f * (float)MAIN_WindowHeight;
                        gokStartDist     = gokPinchPrevDist;
                        gokStartCenX     = gokCentroidPrevX;
                        gokStartCenY     = gokCentroidPrevY;
                        gokGestureMode   = 0;
                        gokOrbitAccumX   = 0.0f;
                        gokOrbitAccumY   = 0.0f;
                        gokOrbitVelX     = 0.0f;
                        gokOrbitVelY     = 0.0f;
                        gokOrbitLastMs   = SDL_GetTicks();
                    }
                }
            }
            if (gokTouchCount == 1)
            {
                /* Dropped from 2 fingers to 1: the trackpad reference still
                   points at the OTHER finger's stale position, which would jump
                   the cursor on the next motion. Use a sentinel so the next
                   FINGERMOTION re-anchors at the remaining finger's position. */
                gokLastFingerX = -1.0f;
                gokAccumX = 0.0f;
                gokAccumY = 0.0f;
            }
            if (gokTouchCount < 2 && gokTouchCamera)
            {
                /* Fingers leaving the glass at speed hand the orbit over to a
                   glide that decays over the next few frames, so the view coasts
                   to a stop instead of freezing the instant contact breaks. Only
                   for a drag that was still moving when it ended: a deliberate
                   slow drag, or one that paused before lifting, stops where the
                   player put it (gokOrbitVel* is zeroed after a stale gap). */
                if (gokGestureMode == 1 && GOK_IN_GAMEPLAY() &&
                    (SDL_GetTicks() - gokOrbitLastMs) <= GOK_GLIDE_STALE_MS)
                {
                    float gx = -gokOrbitVelX * GOK_GLIDE_MS_FRAME * GOK_ORBIT_GAIN;
                    float gy = -gokOrbitVelY * GOK_GLIDE_MS_FRAME * GOK_ORBIT_GAIN;
                    if (SDL_sqrtf(gx * gx + gy * gy) > GOK_GLIDE_MIN)
                    {
                        gokGlideX = gx;
                        gokGlideY = gy;
                    }
                }
                keyPressUp(RMOUSE_BUTTON);
                gokTouchCamera = FALSE;
                gokGestureMode = 0;
            }
            if (gokTouchCount == 0)
            {
                /* Triple-tap (three quick single-finger taps at the same spot,
                   in live gameplay) focuses the camera on the current selection.
                   Evaluated BEFORE gokLongPressFired/gokFinger0LmbDown are reset
                   below, so we only count genuine taps: no drag, no second
                   finger and no long-press. */
                if (GOK_IN_GAMEPLAY() && !gokLongPressFired && !gokFinger0LmbDown && !mouseDisabled)
                {
                    Uint32 nowTap = SDL_GetTicks();
                    float mdx = (pEvent->tfinger.x - gokFinger0DownX) * (float)MAIN_WindowWidth;
                    float mdy = (pEvent->tfinger.y - gokFinger0DownY) * (float)MAIN_WindowHeight;
                    float tapMove = SDL_sqrtf(mdx * mdx + mdy * mdy);
                    if ((nowTap - gokFinger0DownMs) <= 300 &&
                        tapMove <= 0.02f * (float)MAIN_WindowWidth)
                    {                                           /* a clean, quick tap */
                        float sdx = (pEvent->tfinger.x - gokLastTapX) * (float)MAIN_WindowWidth;
                        float sdy = (pEvent->tfinger.y - gokLastTapY) * (float)MAIN_WindowHeight;
                        float tapSpread = SDL_sqrtf(sdx * sdx + sdy * sdy);
                        if ((nowTap - gokLastTapMs) <= 450 &&
                            tapSpread <= 0.06f * (float)MAIN_WindowWidth)
                            gokTapCount++;                      /* part of a multi-tap */
                        else
                            gokTapCount = 1;                    /* a fresh first tap   */
                        gokLastTapMs = nowTap;
                        gokLastTapX  = pEvent->tfinger.x;
                        gokLastTapY  = pEvent->tfinger.y;
                        if (gokTapCount >= 3)
                        {
                            gokCameraFocusSelection();          /* focus current selection */
                            gokTapCount = 0;
                        }
                    }
                    else
                    {
                        gokTapCount = 0;                        /* held/dragged: not a tap */
                    }
                }
                gokLongPressFired = FALSE;
                if (gokMenuPointer)
                {
                    /* Menu direct-pointer release: snap the cursor exactly under
                       the finger and release LMB -> the engine clicks the item
                       there (press happened on FINGERDOWN, so it's a real
                       press->release click across frames). */
                    sdword cx = (sdword)(pEvent->tfinger.x * (float)MAIN_WindowWidth);
                    sdword cy = (sdword)(pEvent->tfinger.y * (float)MAIN_WindowHeight);
                    if (cx < 0) cx = 0; if (cy < 0) cy = 0;
                    if (cx > MAIN_WindowWidth  - 1) cx = MAIN_WindowWidth  - 1;
                    if (cy > MAIN_WindowHeight - 1) cy = MAIN_WindowHeight - 1;
                    mousePositionSet(cx, cy);
                    keyPressUp(LMOUSE_BUTTON);
                    gokMenuPointer = FALSE;
                }
                else if (gokFinger0LmbDown)
                {
                    keyPressUp(LMOUSE_BUTTON);   /* close the band-select drag */
                    gokFinger0LmbDown = FALSE;
                    if (gokAtkBandHeld)
                    {
                        /* Defer the CTRL release by a few frames so the engine
                           sees it held when it processes the LMB-up transition
                           (RPE_ReleaseLeft checks keyIsHit(CONTROLKEY) there). */
                        gokAtkReleaseDelay = 3;
                    }
                }
                else if (gameIsRunning && feMenuLevel == 0
                         && piePointSpecMode != GOK_PSM_IDLE)
                {
                    /* M is up and we deliberately skipped pressing LMB during the
                       drag (avoid band-select). The engine still needs a press+
                       release at the final cursor position so RPE_ReleaseLeft
                       takes the piePointSpecMode == PSM_XY branch and issues
                       clWrapMove to the destination the user dragged to. */
                    keyPressDown(LMOUSE_BUTTON);
                    keyPressUp(LMOUSE_BUTTON);
                }
            }
            break;
#endif

        case SDL_APP_DIDENTERFOREGROUND:
            if (systemActive == FALSE)
            {                                               //we're being activated
                if (utilPlayingIntro)
                {
                    IntroActivateMe();
                }
                else
                {
                    ActivateMe();
                }
            } else return;
        case SDL_APP_WILLENTERBACKGROUND:
            if (systemActive == TRUE)
            {                                               //we're being deactivated
                if (utilPlayingIntro)
                {
                    IntroDeactivateMe();
                }
                else
                {
                    DeactivateMe();
                }
            } else return; // per documentation

        case SDL_KEYUP:                                     //keys up/down
            switch (pEvent->key.keysym.sym)
            {
                case SDLK_ESCAPE:
#if 0	/* Bink */
                    if (!binkDonePlaying)
                    {
                        binkStop();
                    }
                    else
#endif
                    {
                        keyPressUp(pEvent->key.keysym.scancode);
                    }
#if MAIN_MOUSE_FREE
                case SDLK_F11:                              //toggle clipped cursor
                    if (keyIsHit(CONTROLKEY))
                    {
                        utyClipMouse(mouseClipped ^ TRUE);
                    }
                    else
                    {
                        keyPressUp(pEvent->key.keysym.scancode);
                    }
                    break;
#endif
                case SDLK_F12:
                    if (keyIsHit(SHIFTKEY) && keyIsHit(CONTROLKEY))
                    {
                        mainCloseRender();
                        mainShutdownGL();
                        mainRestoreSoftware();
                        mainOpenRender();
                        lodScaleFactor = LOD_ScaleFactor;
                        alodStartup();
                    }
                    break;
                default:
                    keyPressUp(keyLanguageTranslate(pEvent->key.keysym.scancode));//keyPressUp(KeyMapFromWindows(wParam));
            }
            return;

        case SDL_KEYDOWN:
            if (pEvent->key.repeat != 0) //if it's a repeating key
            {
                keyRepeat(keyLanguageTranslate(pEvent->key.keysym.scancode));
            }
            else                         //else it's a freshly-pressed key
            {
                keyPressDown(keyLanguageTranslate(pEvent->key.keysym.scancode));
            }
            return;

        case SDL_TEXTINPUT:
            //printable characters typed on the on-screen (soft) keyboard arrive
            //here as UTF-8 text rather than hardware scancodes; route them into
            //the focused text-entry control. Backspace/Enter/arrows still come
            //through SDL_KEYDOWN above.
            uicTextEntrySoftKeyboardInput(pEvent->text.text);
            return;

        case SDL_USEREVENT:
            CommandProcess(pEvent->user.code);
            return;

        case SDL_MOUSEBUTTONDOWN:
            if (!mouseDisabled)
            {
                Uint32 curr_time = SDL_GetTicks();

                switch (pEvent->button.button)
                {
                    case SDL_BUTTON_LEFT:
                        if (!mbDouble[0] && curr_time - mbDownTime[0] <= 500)
                        {
                            keyPressDown(LMOUSE_DOUBLE);
                            mbDouble[0] = 1;
                        }
                        else
                        {
                            mouseLClick();
                            keyPressDown(LMOUSE_BUTTON);
                            mbDouble[0] = 0;
                        }
                        mbDownTime[0] = curr_time;
                    break;

                    case SDL_BUTTON_MIDDLE:
                        if (!mbDouble[1] && curr_time - mbDownTime[1] <= 500)
                        {
                            keyPressDown(MMOUSE_DOUBLE);
                            mbDouble[1] = 1;
                        }
                        else
                        {
                            keyPressDown(MMOUSE_BUTTON);
                            mbDouble[1] = 0;
                        }
                        mbDownTime[1] = curr_time;
                    break;

                    case SDL_BUTTON_RIGHT:
                        if (!mbDouble[2] && curr_time - mbDownTime[2] <= 500)
                        {
                            keyPressDown(RMOUSE_DOUBLE);
                            mbDouble[2] = 1;
                        }
                        else
                        {
                            keyPressDown(RMOUSE_BUTTON);
                            mbDouble[2] = 0;
                        }
                        mbDownTime[2] = curr_time;
                    break;

               }
            }
            break;

        case SDL_MOUSEWHEEL:
            if (!mouseDisabled)
            {
                if(pEvent->wheel.y == 1)
                    keyPressDown(FLYWHEEL_UP);
                else if(pEvent->wheel.y == -1)
                    keyPressDown(FLYWHEEL_DOWN);
                break;
            }
 
        case SDL_MOUSEBUTTONUP:
            if (!mouseDisabled)
            {
                switch (pEvent->button.button)
                {
                    case SDL_BUTTON_LEFT:
                        keyPressUp(LMOUSE_BUTTON);
                        keyPressUp(LMOUSE_DOUBLE);
                    break;

                    case SDL_BUTTON_MIDDLE:
                        keyPressUp(MMOUSE_BUTTON);
                        keyPressUp(MMOUSE_DOUBLE);
                    break;

                    case SDL_BUTTON_RIGHT:
                        keyPressUp(RMOUSE_BUTTON);
                        keyPressUp(RMOUSE_DOUBLE);
                    break;
                }
            }
            break;
            
        // Currently written with use of SpaceNavigator in mind (since that's
        // what I've got). Needs to be rewritten to be a little more generic
        // using mappings of registered joystick axes to functionality.
        case SDL_JOYAXISMOTION:
            #define DEBUG_JOYSTICK_CAMERA            FALSE
            #define JOYSTICK_SENSITIVITY_THRESHOLD  (10 * SWORD_Max / 100)

            if (pEvent->jaxis.value > -JOYSTICK_SENSITIVITY_THRESHOLD
            &&  pEvent->jaxis.value <  JOYSTICK_SENSITIVITY_THRESHOLD)
            {
                break;
            }
            
            switch (pEvent->jaxis.axis) 
            {
                // zoom: +ve multiplier = zoom out
                
                case 1: // translation (+/-) forwards-backwards 
                    // camJoyZoom = -1 * pEvent->jaxis.value;
                    break;
                    
                case 2: // translation (+/-) up-down
                    camJoyZoom = -1 * pEvent->jaxis.value;
                    break;

                // declination: +ve multiplier = move toward north pole
                
                case 3: // pitch (+/-) back-forward  - declination
                    camJoyDeclination = +1 * pEvent->jaxis.value;
                    break;

                // right ascension: +ve multiplier = anti clockwise about z-axis

                case 0: // translation (+/-) left-right 
                    // camJoyRightAscension = -1 * pEvent->jaxis.value;
                    break;

                case 4: // roll  (+/-) left-right    - rotate
                    // camJoyRightAscension = -1 * pEvent->jaxis.value;
                    break;

                case 5: // yaw   (+/-) right-left    - rotate
                    camJoyRightAscension = -1 * pEvent->jaxis.value;
                    break;

                default: 
                    break; 
            }

#if DEBUG_JOYSTICK_CAMERA            
            dbgMessagef("joystick: dec(%6d) asc(%6d) zoom(%6d)", camJoyDeclination, camJoyRightAscension, camJoyZoom);
#endif
            break; 
    
    
        case SDL_QUIT:
            if (mainActuallyQuit)
            {
                SDL_Event e;
                WindowsCleanup();
                e.quit.type = SDL_QUIT;
                SDL_PushEvent(&e);
            }
            else
            {
                mainActuallyQuit = TRUE;
            }
            return;
    }

} // WindowProc

/*-----------------------------------------------------------------------------
    Name        : InitWindow
    Description : Initialize main window...stuff...
    Inputs      :
    Outputs     :
    Return      : TRUE if successful, FALSE if not
----------------------------------------------------------------------------*/
static bool32 InitWindow ()
{
    unsigned int rinDevCRC;

    /*
     * create a window
     */

    if (mainAutoRenderer)
    {
        if (selectedRES)
        {
            MAIN_WindowWidth  = mainWindowWidth;
            MAIN_WindowHeight = mainWindowHeight;
            MAIN_WindowDepth  = mainWindowDepth;
        }
        else
        {
            mainWindowWidth  = MAIN_WindowWidth;
            mainWindowHeight = MAIN_WindowHeight;
            mainWindowDepth  = MAIN_WindowDepth;
        }
    }

    mainWindowTotalWidth  = MAIN_WindowWidth  + mainWidthAdd;
    mainWindowTotalHeight = MAIN_WindowHeight + mainHeightAdd;

    /* Window created in renderer initialization.. */

    rinEnumerateDevices();

	rinDevCRC = rinDeviceCRC();
    if (opDeviceCRC != rinDevCRC)
    {
        opDeviceIndex = -1;
        if (mainAutoRenderer)
        {
            opDeviceCRC = rinDeviceCRC();
            mainForceSoftware = TRUE;
        }
    }

    if (mainForceSoftware)
    {
        utyForceTopmost(fullScreen);

        mainRescaleMainWindow();

        opDeviceIndex = -1;
    }

    lodScaleFactor = 1.0f;

    return TRUE;
} /* doInit */

/*-----------------------------------------------------------------------------
    Name        : WindowsCleanup
    Description : Closes all windows, frees memory etc.
    Inputs      : void
    Outputs     : ..
    Return      : void
----------------------------------------------------------------------------*/
void WindowsCleanup(void)
{
    utyGameSystemsShutdown();
    rinFreeDevices();
}

/*-----------------------------------------------------------------------------
    Name        : mainCleanupAfterVideo
    Description : possibly delete main DDraw window after playing an AVI if a renderer
                  is about to be initialized that wants to create its own
    Inputs      :
    Outputs     :
    Return      :
----------------------------------------------------------------------------*/
void mainCleanupAfterVideo(void)
{
    if (windowNeedsDeleting)
    {
        windowNeedsDeleting = FALSE;
    }
}

#ifdef __EMSCRIPTEN__
void main_loop() {
    int i;
    SDL_Event event;
    while (SDL_PollEvent(&event)) {
        HandleEvent(&event);

        if (event.type == SDL_WINDOWEVENT) {
            if (event.window.event == SDL_WINDOWEVENT_RESIZED) {
                printf("Resolution change event: %dx%d!\n", event.window.data1, event.window.data2);
                if ((event.window.data1 > 320) && (event.window.data2 > 240))
                {
                    MAIN_WindowWidthActual = event.window.data1;
                    MAIN_WindowHeightActual = event.window.data2;

                    MAIN_WindowWidth = event.window.data1;
                    MAIN_WindowHeight = event.window.data2;

                    // try to find an integer down scaled resolution for UI rendering
                    for (i = 10; i > 0; i--)
                    {
                        // Since the browser window can be resized to any size, we need to allow
                        // for a little more 'fuzziness' in the resolution selection.
                        // Instead of requiring perfect pixel scaling, we allow for a 1 pixel difference.
                        if ((MAIN_WindowWidth % i <= 1) && (MAIN_WindowHeight % i <= 1))
                        {
                            if ((MAIN_WindowWidth / i >= 640) && (MAIN_WindowHeight / i >= 480))
                            {
                                MAIN_WindowWidth /= i;
                                MAIN_WindowHeight /= i;

                                // Calculate the actual render resolution. This might be off by a few pixels
                                MAIN_WindowWidthActual = MAIN_WindowWidth * i;
                                MAIN_WindowHeightActual = MAIN_WindowHeight * i;
                                break;
                            }
                        }
                    }

                    printf("UI resolution: %dx%d\n", MAIN_WindowWidth, MAIN_WindowHeight);
                    printf("Render resolution: %dx%d\n", MAIN_WindowWidthActual, MAIN_WindowHeightActual);

                    (void)utyChangeResolution(MAIN_WindowWidthActual, MAIN_WindowHeightActual, MAIN_WindowDepth);
                }
            }
        }

        if (event.type == SDL_QUIT) {
            SDL_Quit();
            EM_ASM(
                // Send back to root URL
                location.href = "/";
            );
        }
    }

    utyTasksDispatch(); // execute all tasks

    if (opTimerActive) {
        if (taskTimeElapsed > (opTimerStart + opTimerLength)) {
            opTimerExpired();
        }
    }
}

int main (int argc, char* argv[])
{
        // create persistent storage
        EM_ASM(
            // Make a directory other than '/'
            FS.mkdir('/home/web_user/.homeworld/');
            FS.mkdir('/home/web_user/.homeworld/SavedGames/');
            FS.mkdir('/home/web_user/.homeworldDownloadable/');
            FS.mkdir('/home/web_user/.homeworldDownloadable/SavedGames/');
            FS.mkdir('/assets/');

            // Then mount with IDBFS type
            FS.mount(IDBFS, {}, '/home/web_user/.homeworld/SavedGames/');
            FS.mount(IDBFS, {}, '/home/web_user/.homeworldDownloadable/SavedGames/');
            FS.mount(IDBFS, {}, '/assets/');

            // create symlinks to assets
            FS.symlink('/assets/Homeworld.big', 'Homeworld.big');
            FS.symlink('/assets/HW_Comp.vce', 'HW_Comp.vce');
            FS.symlink('/assets/HW_Music.wxd', 'HW_Music.wxd');

            // Then sync
            FS.syncfs(true, function (err) {
                if (err) console.log("FS.syncfs error " + err);

                // continue with main after filesystem is synced
                Module._main_postinit(0, 0);
            });

        );
}

int EMSCRIPTEN_KEEPALIVE main_postinit(int argc, char* argv[]) {
  // file system sync is now complete
  // continue on

#else
int main (int argc, char* argv[])
{
#endif
    static char* errorString = NULL;
#ifdef _WIN32
    static HANDLE hMapping;
#endif
    static bool32 preInit;

#ifdef _WIN32
    //check to see if a copy of the program already running and just exit if so.
    //This messy hack is required because hPrevInstance is not reliable under Win32.
    hMapping = CreateFileMapping( (HANDLE) 0xffffffff,
                    NULL,
                    PAGE_READONLY,
                    0,
                    32,
                    "LSMap" );

    if( hMapping )
    {
        if( GetLastError() == ERROR_ALREADY_EXISTS )
        {
            HWND hWndPrev;

            // Already an instance running. If it has a window yet, restore it.
            hWndPrev = FindWindow(windowTitle, NULL);
            if (hWndPrev)
            {
                OutputDebugString("\r\nProgram already running.\r\n");
                ShowWindow(hWndPrev, SW_RESTORE);
                BringWindowToTop(hWndPrev);
                UpdateWindow(hWndPrev);
            }
            return 0;
        }
    }
#endif  /* Support for other platforms? */

#ifdef __ANDROID__
    /* Point the engine at the app's private external files dir, where the demo
       data (HomeworldDL.big, DL_demo.vce, DL_Music.wxd, Update.big) is pushed
       via adb. HW_Data drives fileHomeworldDataPath; HOME drives the user
       settings/saved-games path. No storage permission needed for this dir. */
    {
        const char *androidData = SDL_AndroidGetExternalStoragePath();
        if (androidData != NULL)
        {
            setenv("HW_Data", androidData, 1);
            setenv("HOME", androidData, 1);
        }
    }
    /* Touch does NOT auto-click. We position the cursor with the finger (absolute)
       in our FINGER handlers, and the user clicks via the on-screen LMB overlay
       button. Disable SDL's automatic touch->mouse synthesis so we have sole
       control of the cursor. */
    SDL_SetHint(SDL_HINT_TOUCH_MOUSE_EVENTS, "0");
#endif

    // set audio resampling to highest quality
    SDL_SetHint(SDL_HINT_AUDIO_RESAMPLING_MODE, "3");

    //load in options from the options file
    utyOptionsFileRead();

    //copy keyboard redefinitions
    opKeyboardLoad();

    /*
    RegisterCommandLine(commandLine);       // make sure you call this before ProcessCommandLine because
                                            // ProcessCommandLine modifies commandLine
    */

    //process the command line, setting flags to be used later
    if (ProcessCommandLine(argc, argv) != OKAY)
    {
        return 0;
    }

    // set everything back to original behaviour
    if (vanillaMode)
    {
        UNIVERSE_UPDATE_RATE_SHIFT = 0;
    }

    if (selectedRES)
    {
        MAIN_WindowWidth  = mainWindowWidth;
        MAIN_WindowHeight = mainWindowHeight;
        MAIN_WindowDepth  = mainWindowDepth;
    }

    //initial game systems startup
    preInit = FALSE;
    if (errorString == NULL)
    {
        errorString = utyGameSystemsPreInit();
    }

    //startup the game window
    if (errorString == NULL)
    {
#ifdef _WIN32
        if (DebugWindow)
        {
            //dbwClose();
        }
#endif
        preInit = TRUE;
        if (!InitWindow())
        {
            errorString = ersWindowInit;
        }
#ifdef _WIN32
        if (DebugWindow)
        {
            /* If porting this back to Windows, you'll need to get a hold of
               values for these (hWnd is in the SDL_SysWMinfo structure, hInst
               would need to be acquired through Windows API calls). */
            //dbwStart((udword)ghInstance, (udword)ghMainWindow);
            utySet(SSA_DebugWindow);
        }
#endif
    }

    mainPlayAVIs = FALSE;
    if (errorString == NULL)
    {
#ifndef HW_GAME_DEMO
        if (enableAVI && fullScreen)
        {
            windowNeedsDeleting = TRUE;
            //set display mode
            /*
            if (!hwSetRes(640, 480, 32))
            {
                hwSetRes(640, 480, 16);
            }
            */
            utyForceTopmost(TRUE);
        }
        else
        {
            windowNeedsDeleting = FALSE;
            /*(void)hwCreateWindow((int)ghMainWindow, MAIN_WindowWidth, MAIN_WindowHeight, MAIN_WindowDepth);*/
            utyForceTopmost(fullScreen);
        }
#else
        windowNeedsDeleting = FALSE;
        /*(void)hwCreateWindow((int)ghMainWindow, MAIN_WindowWidth, MAIN_WindowHeight, MAIN_WindowDepth);*/
        utyForceTopmost(fullScreen);
#endif
        //startup game systems
        if (errorString == NULL)
        {
            errorString = utyGameSystemsInit();
        }
    }

    if (errorString == NULL) {
        preInit = FALSE;

#ifdef __EMSCRIPTEN__
        // 0 fps means to use requestAnimationFrame; non-0 means to use setTimeout.
        emscripten_set_main_loop(main_loop, 0, 1);
#else

        bool32 breakMainLoop = FALSE;

        while (TRUE) {
            // Give sound a break :)
            SDL_Delay(0);

            SDL_Event event;
            while (SDL_PollEvent(&event)) {
                HandleEvent(&event);

                if (event.type == SDL_QUIT) {
                    breakMainLoop = TRUE;
                    break;
                }
            }
            if (breakMainLoop) break;

            uicTextEntrySyncSoftKeyboard(); // show/hide on-screen keyboard with text-entry focus

            utyTasksDispatch(); // execute all tasks

            if (opTimerActive) {
                if (taskTimeElapsed > (opTimerStart + opTimerLength)) {
                    opTimerExpired();
                }
            }
        }
#endif
    } else { // some error on startup, either from preInit or Init()
        if (preInit) {
            (void)utyGameSystemsPreShutdown();
        }
        fprintf(stderr, "%s\n", errorString);
        return ERR_ErrorStart;
    }

    /* Stay clean and fresh... */
    if (SDL_WasInit(SDL_INIT_EVERYTHING))
    {
        SDL_Quit();
    }

    return 0;
}
