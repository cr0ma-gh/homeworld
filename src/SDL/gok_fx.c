/*=============================================================================
    Name    : gok_fx.c
    Purpose : Android "remastered" post-processing.

    Runs once per frame, right before the cursor is drawn and the buffers are
    swapped (rndFlush). The finished frame is copied into a texture and drawn
    back through GLSL shaders:

        level 1  colour grade + edge anti-aliasing + vignette + dither
        level 2  level 1 + bloom (bright pass at 1/4 size, separable blur)

    The engine renders with legacy GL through gl4es; gl4es also accepts GL 2.0
    shaders and framebuffer objects, so this file uses those and puts back
    every piece of state it touches. On any GL failure the effect switches
    itself off and the game renders as before.
=============================================================================*/

#ifdef __ANDROID__

#include <jni.h>
#include <stdio.h>
#include <string.h>

#include <SDL2/SDL.h>

#include "glinc.h"
#include "main.h"
#include "Globals.h"

#define GOK_FX_LOG(...) SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "GoK fx: " __VA_ARGS__)

extern sdword MAIN_WindowWidthActual, MAIN_WindowHeightActual;

static volatile int gokFxLevel = 2;   /* set by the UI thread */
static bool32 gokFxBroken = FALSE;    /* a GL failure: stay off */
/* Set by mrRegionDraw when the 3D view was drawn this frame. Full-screen
   managers (Launch, ...) do not redraw the whole frame: they draw changed
   regions over the previous one. Post-processing such a frame would grade
   the already graded image again every frame, so only fresh frames are. */
bool32 gokFxSceneRendered = FALSE;

static GLuint gokFxProgBright = 0, gokFxProgBlur = 0, gokFxProgFinal = 0;
static GLuint gokFxScene = 0, gokFxBloomTex[2] = { 0, 0 }, gokFxFbo[2] = { 0, 0 };
static int    gokFxW = 0, gokFxH = 0, gokFxBW = 0, gokFxBH = 0;

/*-----------------------------------------------------------------------------
    Shaders (GLSL 1.20; gl4es translates them for GLES2)
-----------------------------------------------------------------------------*/
static const char *gokFxVert =
    "#version 120\n"
    "attribute vec2 aPos;\n"
    "varying vec2 vUv;\n"
    "void main() {\n"
    "    vUv = aPos * 0.5 + 0.5;\n"
    "    gl_Position = vec4(aPos, 0.0, 1.0);\n"
    "}\n";

/* Downsample (4 bilinear taps = 4x4 texels) and keep only bright light,
   with a soft knee so the threshold does not show as an edge. */
static const char *gokFxFragBright =
    "#version 120\n"
    "uniform sampler2D uTex;\n"
    "uniform vec2 uTexel;\n"
    "uniform float uThreshold;\n"
    "varying vec2 vUv;\n"
    "void main() {\n"
    "    vec3 c = texture2D(uTex, vUv + uTexel * vec2(-1.0, -1.0)).rgb\n"
    "           + texture2D(uTex, vUv + uTexel * vec2( 1.0, -1.0)).rgb\n"
    "           + texture2D(uTex, vUv + uTexel * vec2(-1.0,  1.0)).rgb\n"
    "           + texture2D(uTex, vUv + uTexel * vec2( 1.0,  1.0)).rgb;\n"
    "    c *= 0.25;\n"
    "    float l = max(c.r, max(c.g, c.b));\n"
    "    float w = clamp((l - uThreshold) / (1.0 - uThreshold), 0.0, 1.0);\n"
    "    gl_FragColor = vec4(c * w * w, 1.0);\n"
    "}\n";

/* 9-tap Gaussian folded into 5 bilinear fetches along uDir. */
static const char *gokFxFragBlur =
    "#version 120\n"
    "uniform sampler2D uTex;\n"
    "uniform vec2 uDir;\n"
    "varying vec2 vUv;\n"
    "void main() {\n"
    "    vec3 c = texture2D(uTex, vUv).rgb * 0.2270270;\n"
    "    vec2 o1 = uDir * 1.3846154;\n"
    "    vec2 o2 = uDir * 3.2307692;\n"
    "    c += texture2D(uTex, vUv + o1).rgb * 0.3162162;\n"
    "    c += texture2D(uTex, vUv - o1).rgb * 0.3162162;\n"
    "    c += texture2D(uTex, vUv + o2).rgb * 0.0702703;\n"
    "    c += texture2D(uTex, vUv - o2).rgb * 0.0702703;\n"
    "    gl_FragColor = vec4(c, 1.0);\n"
    "}\n";

/* Edge anti-aliasing (blend along the edge where local contrast is high),
   bloom, a gentle filmic curve, saturation, split toning, vignette, dither. */
static const char *gokFxFragFinal =
    "#version 120\n"
    "uniform sampler2D uScene;\n"
    "uniform sampler2D uBloom;\n"
    "uniform vec2 uTexel;\n"
    "uniform float uBloomStr;\n"
    "uniform float uAspect;\n"
    "varying vec2 vUv;\n"
    "float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }\n"
    "void main() {\n"
    "    vec3 cM = texture2D(uScene, vUv).rgb;\n"
    "    float lM = luma(cM);\n"
    "    float lN = luma(texture2D(uScene, vUv + vec2(0.0, uTexel.y)).rgb);\n"
    "    float lS = luma(texture2D(uScene, vUv - vec2(0.0, uTexel.y)).rgb);\n"
    "    float lE = luma(texture2D(uScene, vUv + vec2(uTexel.x, 0.0)).rgb);\n"
    "    float lW = luma(texture2D(uScene, vUv - vec2(uTexel.x, 0.0)).rgb);\n"
    "    float lMin = min(lM, min(min(lN, lS), min(lE, lW)));\n"
    "    float lMax = max(lM, max(max(lN, lS), max(lE, lW)));\n"
    "    vec3 c = cM;\n"
    "    if (lMax - lMin > max(0.05, lMax * 0.15)) {\n"
    "        vec2 g = vec2(lE - lW, lN - lS);\n"
    "        vec2 d = vec2(-g.y, g.x);\n"
    "        d = d / (max(abs(d.x), abs(d.y)) + 1e-4) * uTexel;\n"
    /* only a real edge continues along d; a star or spark (dark all round)
       is left alone so the anti-aliasing never eats it */
    "        float la1 = luma(texture2D(uScene, vUv + d).rgb);\n"
    "        float la2 = luma(texture2D(uScene, vUv - d).rgb);\n"
    "        if (length(g) > 0.0 && max(abs(la1 - lM), abs(la2 - lM)) < 0.5 * (lMax - lMin)) {\n"
    "            vec3 a = 0.5 * (texture2D(uScene, vUv + d * 0.5).rgb + texture2D(uScene, vUv - d * 0.5).rgb);\n"
    "            vec3 b = 0.5 * a + 0.25 * (texture2D(uScene, vUv + d * 1.5).rgb + texture2D(uScene, vUv - d * 1.5).rgb);\n"
    "            float lb = luma(b);\n"
    "            c = (lb < lMin || lb > lMax) ? a : b;\n"
    "        }\n"
    "    }\n"
    "    c += texture2D(uBloom, vUv).rgb * uBloomStr;\n"
    "    c = c / (1.0 + 0.18 * c);\n"                               /* soft shoulder */
    "    c = clamp(c * 1.12, 0.0, 1.0);\n"
    "    c = mix(c, c * c * (3.0 - 2.0 * c), 0.22);\n"              /* contrast */
    "    float l = luma(c);\n"
    "    c = mix(vec3(l), c, 1.14);\n"                              /* saturation */
    "    c += vec3(-0.006, 0.002, 0.016) * (1.0 - l) + vec3(0.014, 0.006, -0.010) * l;\n"
    "    vec2 v = (vUv - 0.5) * vec2(uAspect, 1.0);\n"
    "    c *= 1.0 - 0.32 * smoothstep(0.35, 1.05, length(v));\n"   /* vignette */
    "    float n = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);\n"
    "    c += (n - 0.5) / 255.0;\n"                                 /* dither */
    "    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n"
    "}\n";

/*-----------------------------------------------------------------------------
    GL helpers
-----------------------------------------------------------------------------*/
static GLuint gokFxCompile(GLenum type, const char *src)
{
    GLint ok = 0;
    GLuint s = glCreateShader(type);
    if (s == 0) return 0;
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok)
    {
        char log[512] = "";
        glGetShaderInfoLog(s, sizeof(log), NULL, log);
        GOK_FX_LOG("shader compile failed: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

static GLuint gokFxProgram(const char *frag)
{
    GLint ok = 0;
    GLuint p, vs, fs;
    vs = gokFxCompile(GL_VERTEX_SHADER, gokFxVert);
    fs = gokFxCompile(GL_FRAGMENT_SHADER, frag);
    if (vs == 0 || fs == 0)
    {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    p = glCreateProgram();
    glAttachShader(p, vs);
    glAttachShader(p, fs);
    glBindAttribLocation(p, 0, "aPos");
    glLinkProgram(p);
    glDeleteShader(vs);
    glDeleteShader(fs);
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok)
    {
        char log[512] = "";
        glGetProgramInfoLog(p, sizeof(log), NULL, log);
        GOK_FX_LOG("program link failed: %s", log);
        glDeleteProgram(p);
        return 0;
    }
    return p;
}

static GLuint gokFxTexture(int w, int h)
{
    GLuint t = 0;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    return t;
}

static void gokFxFreeTargets(void)
{
    if (gokFxScene) glDeleteTextures(1, &gokFxScene);
    if (gokFxBloomTex[0]) glDeleteTextures(2, gokFxBloomTex);
    if (gokFxFbo[0]) glDeleteFramebuffers(2, gokFxFbo);
    gokFxScene = 0;
    gokFxBloomTex[0] = gokFxBloomTex[1] = 0;
    gokFxFbo[0] = gokFxFbo[1] = 0;
    gokFxW = gokFxH = 0;
}

/* (Re)create programs and render targets for a w x h frame. */
static bool32 gokFxSetup(int w, int h)
{
    int i;
    if (gokFxProgFinal == 0)
    {
        gokFxProgBright = gokFxProgram(gokFxFragBright);
        gokFxProgBlur   = gokFxProgram(gokFxFragBlur);
        gokFxProgFinal  = gokFxProgram(gokFxFragFinal);
        if (!gokFxProgBright || !gokFxProgBlur || !gokFxProgFinal) return FALSE;
    }
    gokFxFreeTargets();

    gokFxW = w;
    gokFxH = h;
    gokFxBW = w / 4 > 1 ? w / 4 : 1;
    gokFxBH = h / 4 > 1 ? h / 4 : 1;
    gokFxScene = gokFxTexture(w, h);
    glGenFramebuffers(2, gokFxFbo);
    for (i = 0; i < 2; i++)
    {
        gokFxBloomTex[i] = gokFxTexture(gokFxBW, gokFxBH);
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxFbo[i]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gokFxBloomTex[i], 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
        {
            GOK_FX_LOG("bloom framebuffer incomplete");
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            return FALSE;
        }
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    GOK_FX_LOG("ready, %dx%d (bloom %dx%d)", w, h, gokFxBW, gokFxBH);
    return TRUE;
}

static void gokFxQuad(void)
{
    static const GLfloat quad[8] = { -1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f };
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, quad);
    glEnableVertexAttribArray(0);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(0);
}

static void gokFxBindTex(GLenum unit, GLuint tex)
{
    glActiveTexture(unit);
    glBindTexture(GL_TEXTURE_2D, tex);
}

/*-----------------------------------------------------------------------------
    Name        : gokFxApply
    Description : Post-process the finished frame in the back buffer.
                  Called from rndFlush (game thread) before the cursor draw.
-----------------------------------------------------------------------------*/
void gokFxApply(void)
{
    int level = gokFxLevel;
    int w = MAIN_WindowWidthActual, h = MAIN_WindowHeightActual;
    GLint prevTex0 = 0, prevTex1 = 0, prevActive = 0, prevProg = 0, prevFbo = 0;

    bool32 fresh = gokFxSceneRendered;
    gokFxSceneRendered = FALSE;

    if (!fresh || level <= 0 || gokFxBroken || !gameIsRunning || w <= 0 || h <= 0) return;

    while (glGetError() != GL_NO_ERROR) { }   /* don't blame us for older errors */

    glGetIntegerv(GL_ACTIVE_TEXTURE, &prevActive);
    glActiveTexture(GL_TEXTURE1);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex1);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex0);
    glGetIntegerv(GL_CURRENT_PROGRAM, &prevProg);
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prevFbo);
    glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT |
                 GL_VIEWPORT_BIT | GL_SCISSOR_BIT);

    /* textures lost with the context (app restored) -> rebuild */
    if (w != gokFxW || h != gokFxH || !glIsTexture(gokFxScene))
    {
        if (!glIsProgram(gokFxProgFinal)) gokFxProgBright = gokFxProgBlur = gokFxProgFinal = 0;
        if (!gokFxSetup(w, h))
        {
            gokFxBroken = TRUE;
            GOK_FX_LOG("setup failed, post-processing disabled");
            goto restore;
        }
    }

    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_ALPHA_TEST);
    glDisable(GL_FOG);
    glDisable(GL_LIGHTING);
    glDepthMask(GL_FALSE);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);

    /* the finished frame -> scene texture */
    gokFxBindTex(GL_TEXTURE0, gokFxScene);
    glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);

    if (level >= 2)
    {
        /* bright pass -> A, blur A -> B (horizontal), B -> A (vertical) */
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxFbo[0]);
        glViewport(0, 0, gokFxBW, gokFxBH);
        glUseProgram(gokFxProgBright);
        glUniform1i(glGetUniformLocation(gokFxProgBright, "uTex"), 0);
        glUniform2f(glGetUniformLocation(gokFxProgBright, "uTexel"), 1.0f / (float)w, 1.0f / (float)h);
        glUniform1f(glGetUniformLocation(gokFxProgBright, "uThreshold"), 0.62f);
        gokFxQuad();

        glUseProgram(gokFxProgBlur);
        glUniform1i(glGetUniformLocation(gokFxProgBlur, "uTex"), 0);
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxFbo[1]);
        gokFxBindTex(GL_TEXTURE0, gokFxBloomTex[0]);
        glUniform2f(glGetUniformLocation(gokFxProgBlur, "uDir"), 1.0f / (float)gokFxBW, 0.0f);
        gokFxQuad();
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxFbo[0]);
        gokFxBindTex(GL_TEXTURE0, gokFxBloomTex[1]);
        glUniform2f(glGetUniformLocation(gokFxProgBlur, "uDir"), 0.0f, 1.0f / (float)gokFxBH);
        gokFxQuad();
    }

    /* composite back into the frame */
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prevFbo);
    glViewport(0, 0, w, h);
    glUseProgram(gokFxProgFinal);
    gokFxBindTex(GL_TEXTURE1, gokFxBloomTex[0]);
    gokFxBindTex(GL_TEXTURE0, gokFxScene);
    glUniform1i(glGetUniformLocation(gokFxProgFinal, "uScene"), 0);
    glUniform1i(glGetUniformLocation(gokFxProgFinal, "uBloom"), 1);
    glUniform2f(glGetUniformLocation(gokFxProgFinal, "uTexel"), 1.0f / (float)w, 1.0f / (float)h);
    glUniform1f(glGetUniformLocation(gokFxProgFinal, "uBloomStr"), level >= 2 ? 0.7f : 0.0f);
    glUniform1f(glGetUniformLocation(gokFxProgFinal, "uAspect"), (float)w / (float)h);
    gokFxQuad();

    if (glGetError() != GL_NO_ERROR)
    {
        gokFxBroken = TRUE;
        GOK_FX_LOG("GL error, post-processing disabled");
    }

restore:
    glUseProgram((GLuint)prevProg);
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prevFbo);
    glPopAttrib();
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, (GLuint)prevTex1);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, (GLuint)prevTex0);
    glActiveTexture((GLenum)prevActive);
}

/* 0 = classic, 1 = remastered, 2 = remastered + bloom */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetFxLevel(JNIEnv *env, jobject obj, jint level)
{
    (void)env; (void)obj;
    gokFxLevel = level < 0 ? 0 : (level > 2 ? 2 : level);
}

#endif /* __ANDROID__ */
