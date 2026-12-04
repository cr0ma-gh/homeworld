/*=============================================================================
    Name    : gok_fx.c
    Purpose : Android "remastered" rendering.

    While a game is running, every frame is drawn into an offscreen
    framebuffer (colour texture + depth texture) instead of the window:

      gokFxBeginFrame     rndRenderTask, before the frame clear: bind it
      gokFxCaptureView    rndMainViewRenderFunction: the 3D projection
      gokFxSetLight       lightPositionSet: the sun, in eye space
      gokFxAfterScene     mrRegionDraw, right after the 3D view and before
                          the 2D overlays: ambient occlusion + sun shadows,
                          multiplied into the scene
      gokFxApply          rndFlush, before the cursor: bloom, colour grade,
                          anti-aliasing, vignette -> the window

    Levels: 0 classic (no redirection at all)
            1 remastered  colour grade, anti-aliasing, vignette, dither
            2 + bloom
            3 + shadows   screen-space ambient occlusion and contact shadows
                          cast along the sun direction (needs depth textures;
                          without them level 3 behaves as level 2)

    Because the frame lives in our own framebuffer, screens that redraw only
    the regions that changed (Launch Manager, ...) keep working: they draw
    over the previous, ungraded, contents, and the grade is applied fresh on
    the way to the window every frame.

    The engine renders with legacy GL through gl4es; gl4es also accepts GL 2.0
    shaders and framebuffer objects. Every piece of GL state touched here is
    put back. On any GL failure everything switches off and the game renders
    straight to the window as before.
=============================================================================*/

#ifdef __ANDROID__

#include <jni.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#include <SDL2/SDL.h>

#include "glinc.h"
#include "main.h"
#include "Globals.h"

#define GOK_FX_LOG(...) SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "GoK fx: " __VA_ARGS__)

#ifndef GL_DEPTH_COMPONENT24
#define GL_DEPTH_COMPONENT24 0x81A6
#endif

extern sdword MAIN_WindowWidthActual, MAIN_WindowHeightActual;

static volatile int gokFxLevel = 3;   /* set by the UI thread */
static bool32 gokFxBroken = FALSE;    /* a GL failure: stay off */
static bool32 gokFxRedirected = FALSE;/* this frame is going into our framebuffer */
static bool32 gokFxHaveDepthTex = FALSE;

/* captured each frame from the 3D view */
static GLfloat gokFxProj[16];
static bool32  gokFxProjValid = FALSE;
static GLfloat gokFxLightEye[4] = { 0.0f, 0.0f, 1.0f, 0.0f };
static bool32  gokFxWantLight = FALSE, gokFxLightValid = FALSE;

static GLuint gokFxProgBright = 0, gokFxProgBlur = 0, gokFxProgFinal = 0;
static GLuint gokFxProgAO = 0, gokFxProgAOBlur = 0, gokFxProgMul = 0;

static GLuint gokFxSceneFbo = 0, gokFxSceneTex = 0, gokFxDepthTex = 0, gokFxDepthRb = 0;
static GLuint gokFxBloomTex[2] = { 0, 0 }, gokFxBloomFbo[2] = { 0, 0 };
static GLuint gokFxAOTex[2] = { 0, 0 }, gokFxAOFbo[2] = { 0, 0 };
static int    gokFxW = 0, gokFxH = 0, gokFxBW = 0, gokFxBH = 0, gokFxAW = 0, gokFxAH = 0;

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

/* Ambient occlusion + sun contact shadows from the depth buffer, at half
   size. View-space positions are rebuilt from depth with the captured
   projection (uProj = P[0], P[5], P[10], P[14]); normals from neighbouring
   depths. AO: 8 samples on a rotated spiral, radius proportional to the
   distance so it looks the same at any zoom. Shadows: march from the
   surface towards the sun and look for something in front of the ray.
   Output: r = light factor (1 = untouched). */
static const char *gokFxFragAO =
    "#version 120\n"
    "uniform sampler2D uDepth;\n"
    "uniform vec4 uProj;\n"
    "uniform vec4 uLight;\n"          /* eye space; w = 0: direction to the sun */
    "uniform vec2 uTexel;\n"          /* full-size texel */
    "uniform float uAspect;\n"
    "uniform float uRadius;\n"        /* AO radius, fraction of screen height */
    "uniform float uShadowLen;\n"     /* shadow ray length, in AO radii */
    "uniform float uShadowOn;\n"
    "varying vec2 vUv;\n"
    "vec3 viewPos(vec2 uv) {\n"
    "    float d = texture2D(uDepth, uv).r;\n"
    "    float z = -uProj.w / ((d * 2.0 - 1.0) + uProj.z);\n"
    "    vec2 ndc = uv * 2.0 - 1.0;\n"
    "    return vec3(ndc.x * -z / uProj.x, ndc.y * -z / uProj.y, z);\n"
    "}\n"
    "void main() {\n"
    "    float d0 = texture2D(uDepth, vUv).r;\n"
    "    if (d0 >= 0.99999) { gl_FragColor = vec4(1.0); return; }\n"   /* space: nothing to shade */
    "    vec3 p = viewPos(vUv);\n"
    "    vec3 pr = viewPos(vUv + vec2(uTexel.x * 2.0, 0.0));\n"
    "    vec3 pl = viewPos(vUv - vec2(uTexel.x * 2.0, 0.0));\n"
    "    vec3 pu = viewPos(vUv + vec2(0.0, uTexel.y * 2.0));\n"
    "    vec3 pd = viewPos(vUv - vec2(0.0, uTexel.y * 2.0));\n"
    "    vec3 dx = abs(pr.z - p.z) < abs(p.z - pl.z) ? pr - p : p - pl;\n"
    "    vec3 dy = abs(pu.z - p.z) < abs(p.z - pd.z) ? pu - p : p - pd;\n"
    "    vec3 n = normalize(cross(dx, dy));\n"
    "    if (dot(n, -p) < 0.0) n = -n;\n"
    "    float dist = -p.z;\n"
    "    float rv = uRadius * 2.0 * dist / uProj.y;\n"   /* AO radius in view units */
    "    float rot = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) * 6.2831853;\n"
    "    float occ = 0.0;\n"
    "    for (int i = 0; i < 8; i++) {\n"
    "        float fi = float(i);\n"
    "        float a = fi * 2.3999632 + rot;\n"
    "        float r = uRadius * (fi + 1.0) / 8.0;\n"
    "        vec2 suv = vUv + vec2(cos(a) / uAspect, sin(a)) * r;\n"
    "        vec3 v = viewPos(suv) - p;\n"
    "        float l = length(v) + 1e-4;\n"
    "        float range = 1.0 - smoothstep(rv, rv * 2.0, l);\n"
    "        occ += max(0.0, dot(n, v) / l - 0.2) * range;\n"
    "    }\n"
    "    float ao = clamp(1.0 - occ / 8.0 * 1.6, 0.0, 1.0);\n"
    "    float shadow = 0.0;\n"
    "    vec3 L = uLight.w == 0.0 ? normalize(uLight.xyz) : normalize(uLight.xyz - p);\n"
    "    float ndl = dot(n, L);\n"
    "    if (uShadowOn > 0.5 && ndl > 0.0) {\n"
    "        float len = rv * uShadowLen;\n"
    "        vec3 o = p + n * rv * 0.25;\n"
    "        for (int k = 1; k <= 12; k++) {\n"
    "            float t = float(k) / 12.0;\n"
    "            vec3 q = o + L * len * t * t;\n"              /* denser near the surface */
    "            if (q.z >= -0.001) break;\n"
    "            vec2 quv = vec2(uProj.x * q.x / -q.z, uProj.y * q.y / -q.z) * 0.5 + 0.5;\n"
    "            if (quv.x < 0.0 || quv.x > 1.0 || quv.y < 0.0 || quv.y > 1.0) break;\n"
    "            float sd = texture2D(uDepth, quv).r;\n"
    "            if (sd >= 0.99999) continue;\n"
    "            float sz = viewPos(quv).z;\n"
    "            float front = sz - q.z;\n"                    /* > 0: surface nearer than the ray */
    "            float hit = smoothstep(rv * 0.1, rv * 0.4, front) * (1.0 - smoothstep(len * 0.2, len * 0.4, front));\n"
    "            shadow = max(shadow, hit * (1.0 - t * 0.7));\n"
    "        }\n"
    "        shadow *= smoothstep(0.0, 0.25, ndl);\n"
    "    }\n"
    "    gl_FragColor = vec4(vec3(ao * (1.0 - 0.6 * shadow)), 1.0);\n"
    "}\n";

/* Depth-aware blur of the light factor, so shadows don't bleed across
   silhouettes onto the ship behind. */
static const char *gokFxFragAOBlur =
    "#version 120\n"
    "uniform sampler2D uTex;\n"
    "uniform sampler2D uDepth;\n"
    "uniform vec2 uDir;\n"
    "uniform vec4 uProj;\n"
    "varying vec2 vUv;\n"
    "float linz(vec2 uv) {\n"
    "    float d = texture2D(uDepth, uv).r;\n"
    "    return uProj.w / ((d * 2.0 - 1.0) + uProj.z);\n"
    "}\n"
    "void main() {\n"
    "    float zc = linz(vUv);\n"
    "    float sum = 0.0, wsum = 0.0;\n"
    "    for (int i = -3; i <= 3; i++) {\n"
    "        vec2 uv = vUv + uDir * float(i);\n"
    "        float w = exp(-float(i * i) / 6.0);\n"
    "        w *= max(0.0, 1.0 - abs(linz(uv) - zc) / (abs(zc) * 0.05 + 1e-4));\n"
    "        sum += texture2D(uTex, uv).r * w;\n"
    "        wsum += w;\n"
    "    }\n"
    "    float f = wsum > 0.0 ? sum / wsum : texture2D(uTex, vUv).r;\n"
    "    gl_FragColor = vec4(vec3(f), 1.0);\n"
    "}\n";

/* Multiply the light factor into the scene (blend DST * SRC). */
static const char *gokFxFragMul =
    "#version 120\n"
    "uniform sampler2D uTex;\n"
    "varying vec2 vUv;\n"
    "void main() {\n"
    "    gl_FragColor = vec4(vec3(texture2D(uTex, vUv).r), 1.0);\n"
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

static GLuint gokFxTexture(int w, int h, GLenum filter)
{
    GLuint t = 0;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    return t;
}

static bool32 gokFxColorTarget(GLuint fbo, GLuint tex)
{
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

static void gokFxFreeTargets(void)
{
    if (gokFxSceneTex)    glDeleteTextures(1, &gokFxSceneTex);
    if (gokFxDepthTex)    glDeleteTextures(1, &gokFxDepthTex);
    if (gokFxDepthRb)     glDeleteRenderbuffers(1, &gokFxDepthRb);
    if (gokFxSceneFbo)    glDeleteFramebuffers(1, &gokFxSceneFbo);
    if (gokFxBloomTex[0]) glDeleteTextures(2, gokFxBloomTex);
    if (gokFxBloomFbo[0]) glDeleteFramebuffers(2, gokFxBloomFbo);
    if (gokFxAOTex[0])    glDeleteTextures(2, gokFxAOTex);
    if (gokFxAOFbo[0])    glDeleteFramebuffers(2, gokFxAOFbo);
    gokFxSceneTex = gokFxDepthTex = gokFxDepthRb = gokFxSceneFbo = 0;
    gokFxBloomTex[0] = gokFxBloomTex[1] = gokFxBloomFbo[0] = gokFxBloomFbo[1] = 0;
    gokFxAOTex[0] = gokFxAOTex[1] = gokFxAOFbo[0] = gokFxAOFbo[1] = 0;
    gokFxW = gokFxH = 0;
}

/* The scene framebuffer: colour texture + depth texture when the device
   can render depth into a texture (shadows need it), else a depth
   renderbuffer. */
static bool32 gokFxSceneTarget(int w, int h)
{
    glGenFramebuffers(1, &gokFxSceneFbo);
    gokFxSceneTex = gokFxTexture(w, h, GL_LINEAR);
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxSceneFbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gokFxSceneTex, 0);

    gokFxHaveDepthTex = FALSE;
    {
        static const GLenum types[2] = { GL_UNSIGNED_INT, GL_UNSIGNED_SHORT };
        int i;
        for (i = 0; i < 2 && !gokFxHaveDepthTex; i++)
        {
            glGenTextures(1, &gokFxDepthTex);
            glBindTexture(GL_TEXTURE_2D, gokFxDepthTex);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT, w, h, 0, GL_DEPTH_COMPONENT, types[i], NULL);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, gokFxDepthTex, 0);
            while (glGetError() != GL_NO_ERROR) { }
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
            {
                gokFxHaveDepthTex = TRUE;
            }
            else
            {
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, 0, 0);
                glDeleteTextures(1, &gokFxDepthTex);
                gokFxDepthTex = 0;
            }
        }
    }
    if (!gokFxHaveDepthTex)
    {
        glGenRenderbuffers(1, &gokFxDepthRb);
        glBindRenderbuffer(GL_RENDERBUFFER, gokFxDepthRb);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, w, h);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, gokFxDepthRb);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
        {
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, w, h);
        }
        glBindRenderbuffer(GL_RENDERBUFFER, 0);
    }
    while (glGetError() != GL_NO_ERROR) { }
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

/* (Re)create programs and render targets for a w x h frame. */
static bool32 gokFxSetup(int w, int h)
{
    int i;
    bool32 ok = TRUE;
    if (gokFxProgFinal == 0)
    {
        gokFxProgBright = gokFxProgram(gokFxFragBright);
        gokFxProgBlur   = gokFxProgram(gokFxFragBlur);
        gokFxProgFinal  = gokFxProgram(gokFxFragFinal);
        if (!gokFxProgBright || !gokFxProgBlur || !gokFxProgFinal) return FALSE;
        /* the shadow programs are optional: without them level 3 = level 2 */
        gokFxProgAO     = gokFxProgram(gokFxFragAO);
        gokFxProgAOBlur = gokFxProgram(gokFxFragAOBlur);
        gokFxProgMul    = gokFxProgram(gokFxFragMul);
    }
    gokFxFreeTargets();

    gokFxW = w;
    gokFxH = h;
    gokFxBW = w / 4 > 1 ? w / 4 : 1;
    gokFxBH = h / 4 > 1 ? h / 4 : 1;
    gokFxAW = w / 2 > 1 ? w / 2 : 1;
    gokFxAH = h / 2 > 1 ? h / 2 : 1;

    if (!gokFxSceneTarget(w, h))
    {
        GOK_FX_LOG("scene framebuffer incomplete");
        ok = FALSE;
    }
    glGenFramebuffers(2, gokFxBloomFbo);
    glGenFramebuffers(2, gokFxAOFbo);
    for (i = 0; i < 2 && ok; i++)
    {
        gokFxBloomTex[i] = gokFxTexture(gokFxBW, gokFxBH, GL_LINEAR);
        gokFxAOTex[i]    = gokFxTexture(gokFxAW, gokFxAH, GL_LINEAR);
        if (!gokFxColorTarget(gokFxBloomFbo[i], gokFxBloomTex[i]) ||
            !gokFxColorTarget(gokFxAOFbo[i], gokFxAOTex[i]))
        {
            GOK_FX_LOG("effect framebuffer incomplete");
            ok = FALSE;
        }
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (ok)
    {
        GOK_FX_LOG("ready, %dx%d, depth texture %s, shadows %s", w, h,
                   gokFxHaveDepthTex ? "yes" : "no",
                   (gokFxHaveDepthTex && gokFxProgAO && gokFxProgAOBlur && gokFxProgMul) ? "on" : "off");
    }
    return ok;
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

/* Saved engine state around a pass. */
typedef struct
{
    GLint tex0, tex1, active, prog, fbo;
} GokFxSaved;

static void gokFxSave(GokFxSaved *s)
{
    glGetIntegerv(GL_ACTIVE_TEXTURE, &s->active);
    glActiveTexture(GL_TEXTURE1);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &s->tex1);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &s->tex0);
    glGetIntegerv(GL_CURRENT_PROGRAM, &s->prog);
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &s->fbo);
    glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT |
                 GL_VIEWPORT_BIT | GL_SCISSOR_BIT);
    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_ALPHA_TEST);
    glDisable(GL_FOG);
    glDisable(GL_LIGHTING);
    glDepthMask(GL_FALSE);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
}

static void gokFxRestore(const GokFxSaved *s, GLuint fbo)
{
    glUseProgram((GLuint)s->prog);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glPopAttrib();
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, (GLuint)s->tex1);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, (GLuint)s->tex0);
    glActiveTexture((GLenum)s->active);
}

static void gokFxFail(const char *what)
{
    gokFxBroken = TRUE;
    GOK_FX_LOG("%s, effects disabled", what);
}

/*-----------------------------------------------------------------------------
    Hooks
-----------------------------------------------------------------------------*/

/* rndRenderTask, before the frame is cleared: draw this frame into the
   scene framebuffer. */
void gokFxBeginFrame(void)
{
    int w = MAIN_WindowWidthActual, h = MAIN_WindowHeightActual;

    gokFxRedirected = FALSE;
    gokFxProjValid = FALSE;
    gokFxLightValid = FALSE;
    if (gokFxLevel <= 0 || gokFxBroken || !gameIsRunning || w <= 0 || h <= 0) return;

    while (glGetError() != GL_NO_ERROR) { }   /* don't blame us for older errors */

    /* size changed, or textures lost with the context (app restored) */
    if (w != gokFxW || h != gokFxH || !glIsTexture(gokFxSceneTex))
    {
        GokFxSaved s;
        gokFxSave(&s);
        if (!glIsProgram(gokFxProgFinal))
            gokFxProgBright = gokFxProgBlur = gokFxProgFinal = gokFxProgAO = gokFxProgAOBlur = gokFxProgMul = 0;
        if (!gokFxSetup(w, h))
        {
            gokFxFail("setup failed");
            gokFxRestore(&s, 0);
            return;
        }
        gokFxRestore(&s, 0);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxSceneFbo);
    gokFxRedirected = TRUE;
}

/* rndMainViewRenderFunction, right after the 3D projection is set. */
void gokFxCaptureView(void)
{
    if (!gokFxRedirected) return;
    glGetFloatv(GL_PROJECTION_MATRIX, gokFxProj);
    gokFxProjValid = gokFxProj[11] < -0.5f;   /* a perspective projection */
    gokFxWantLight = TRUE;
}

/* lightPositionSet: the first light set after the 3D projection is the
   main view's sun; keep it in eye space (modelview m * position). */
void gokFxSetLight(const float *pos, const float *m)
{
    if (!gokFxWantLight) return;
    gokFxWantLight = FALSE;
    gokFxLightEye[0] = m[0] * pos[0] + m[4] * pos[1] + m[8]  * pos[2] + m[12] * pos[3];
    gokFxLightEye[1] = m[1] * pos[0] + m[5] * pos[1] + m[9]  * pos[2] + m[13] * pos[3];
    gokFxLightEye[2] = m[2] * pos[0] + m[6] * pos[1] + m[10] * pos[2] + m[14] * pos[3];
    gokFxLightEye[3] = pos[3];
    gokFxLightValid = TRUE;
}

/* mrRegionDraw, right after the 3D view and before the 2D overlays:
   ambient occlusion and sun shadows into the scene. */
void gokFxAfterScene(void)
{
    GokFxSaved s;
    float aspect;

    gokFxWantLight = FALSE;
    if (!gokFxRedirected || gokFxLevel < 3 || !gokFxHaveDepthTex || !gokFxProjValid
        || !gokFxProgAO || !gokFxProgAOBlur || !gokFxProgMul) return;

    aspect = (float)gokFxW / (float)gokFxH;
    gokFxSave(&s);

    /* depth -> light factor (half size) */
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxAOFbo[0]);
    glViewport(0, 0, gokFxAW, gokFxAH);
    gokFxBindTex(GL_TEXTURE0, gokFxDepthTex);
    glUseProgram(gokFxProgAO);
    glUniform1i(glGetUniformLocation(gokFxProgAO, "uDepth"), 0);
    glUniform4f(glGetUniformLocation(gokFxProgAO, "uProj"),
                gokFxProj[0], gokFxProj[5], gokFxProj[10], gokFxProj[14]);
    glUniform4f(glGetUniformLocation(gokFxProgAO, "uLight"),
                gokFxLightEye[0], gokFxLightEye[1], gokFxLightEye[2], gokFxLightEye[3]);
    glUniform2f(glGetUniformLocation(gokFxProgAO, "uTexel"), 1.0f / (float)gokFxW, 1.0f / (float)gokFxH);
    glUniform1f(glGetUniformLocation(gokFxProgAO, "uAspect"), aspect);
    glUniform1f(glGetUniformLocation(gokFxProgAO, "uRadius"), 0.03f);
    glUniform1f(glGetUniformLocation(gokFxProgAO, "uShadowLen"), 8.0f);
    glUniform1f(glGetUniformLocation(gokFxProgAO, "uShadowOn"), gokFxLightValid ? 1.0f : 0.0f);
    gokFxQuad();

    /* depth-aware blur, horizontal then vertical */
    glUseProgram(gokFxProgAOBlur);
    glUniform1i(glGetUniformLocation(gokFxProgAOBlur, "uTex"), 0);
    glUniform1i(glGetUniformLocation(gokFxProgAOBlur, "uDepth"), 1);
    glUniform4f(glGetUniformLocation(gokFxProgAOBlur, "uProj"),
                gokFxProj[0], gokFxProj[5], gokFxProj[10], gokFxProj[14]);
    gokFxBindTex(GL_TEXTURE1, gokFxDepthTex);
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxAOFbo[1]);
    gokFxBindTex(GL_TEXTURE0, gokFxAOTex[0]);
    glUniform2f(glGetUniformLocation(gokFxProgAOBlur, "uDir"), 1.0f / (float)gokFxAW, 0.0f);
    gokFxQuad();
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxAOFbo[0]);
    gokFxBindTex(GL_TEXTURE0, gokFxAOTex[1]);
    glUniform2f(glGetUniformLocation(gokFxProgAOBlur, "uDir"), 0.0f, 1.0f / (float)gokFxAH);
    gokFxQuad();

    /* scene *= light factor */
    glBindFramebuffer(GL_FRAMEBUFFER, gokFxSceneFbo);
    glViewport(0, 0, gokFxW, gokFxH);
    glEnable(GL_BLEND);
    glBlendFunc(GL_DST_COLOR, GL_ZERO);
    glUseProgram(gokFxProgMul);
    glUniform1i(glGetUniformLocation(gokFxProgMul, "uTex"), 0);
    gokFxBindTex(GL_TEXTURE0, gokFxAOTex[0]);
    gokFxQuad();

    if (glGetError() != GL_NO_ERROR)
    {
        /* only the shadow pass is at fault: drop it, keep the rest */
        gokFxProgAO = 0;
        GOK_FX_LOG("shadow pass GL error, shadows disabled");
    }
    gokFxRestore(&s, gokFxSceneFbo);
}

/*-----------------------------------------------------------------------------
    Name        : gokFxApply
    Description : Bloom, grade and anti-alias the scene framebuffer into the
                  window. Called from rndFlush (game thread) before the
                  cursor draw.
-----------------------------------------------------------------------------*/
void gokFxApply(void)
{
    GokFxSaved s;
    int level = gokFxLevel;
    int w = gokFxW, h = gokFxH;

    if (!gokFxRedirected) return;
    gokFxRedirected = FALSE;

    gokFxSave(&s);

    if (level >= 2)
    {
        /* bright pass -> A, blur A -> B (horizontal), B -> A (vertical) */
        gokFxBindTex(GL_TEXTURE0, gokFxSceneTex);
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxBloomFbo[0]);
        glViewport(0, 0, gokFxBW, gokFxBH);
        glUseProgram(gokFxProgBright);
        glUniform1i(glGetUniformLocation(gokFxProgBright, "uTex"), 0);
        glUniform2f(glGetUniformLocation(gokFxProgBright, "uTexel"), 1.0f / (float)w, 1.0f / (float)h);
        glUniform1f(glGetUniformLocation(gokFxProgBright, "uThreshold"), 0.62f);
        gokFxQuad();

        glUseProgram(gokFxProgBlur);
        glUniform1i(glGetUniformLocation(gokFxProgBlur, "uTex"), 0);
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxBloomFbo[1]);
        gokFxBindTex(GL_TEXTURE0, gokFxBloomTex[0]);
        glUniform2f(glGetUniformLocation(gokFxProgBlur, "uDir"), 1.0f / (float)gokFxBW, 0.0f);
        gokFxQuad();
        glBindFramebuffer(GL_FRAMEBUFFER, gokFxBloomFbo[0]);
        gokFxBindTex(GL_TEXTURE0, gokFxBloomTex[1]);
        glUniform2f(glGetUniformLocation(gokFxProgBlur, "uDir"), 0.0f, 1.0f / (float)gokFxBH);
        gokFxQuad();
    }

    /* composite into the window */
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glViewport(0, 0, w, h);
    glUseProgram(gokFxProgFinal);
    gokFxBindTex(GL_TEXTURE1, gokFxBloomTex[0]);
    gokFxBindTex(GL_TEXTURE0, gokFxSceneTex);
    glUniform1i(glGetUniformLocation(gokFxProgFinal, "uScene"), 0);
    glUniform1i(glGetUniformLocation(gokFxProgFinal, "uBloom"), 1);
    glUniform2f(glGetUniformLocation(gokFxProgFinal, "uTexel"), 1.0f / (float)w, 1.0f / (float)h);
    glUniform1f(glGetUniformLocation(gokFxProgFinal, "uBloomStr"), level >= 2 ? 0.7f : 0.0f);
    glUniform1f(glGetUniformLocation(gokFxProgFinal, "uAspect"), (float)w / (float)h);
    gokFxQuad();

    if (glGetError() != GL_NO_ERROR) gokFxFail("GL error");

    /* the cursor and the swap go to the window */
    gokFxRestore(&s, 0);
}

/* 0 = classic, 1 = remastered, 2 = + bloom, 3 = + shadows */
JNIEXPORT void JNICALL
Java_org_homeworld_gok_HomeworldActivity_nativeSetFxLevel(JNIEnv *env, jobject obj, jint level)
{
    (void)env; (void)obj;
    gokFxLevel = level < 0 ? 0 : (level > 3 ? 3 : level);
}

#endif /* __ANDROID__ */
