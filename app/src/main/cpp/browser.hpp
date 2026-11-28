#pragma once
#include <jni.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <array>
#include <stdexcept>
#include <string>
#include <vector>

constexpr int PanelW=1280, PanelH=800, DepthW=224, DepthH=168;
struct Browser {
    JNIEnv* env;
    jobject host, activity;
    jclass cls;
    jmethodID alive, sample, submit, output, bounds, transform, attach, pointer, error;
    jfieldID modeField, pausedField, cursorX, cursorY;
    EGLDisplay display=EGL_NO_DISPLAY;
    EGLContext context=EGL_NO_CONTEXT;
    EGLConfig config=nullptr;
    EGLSurface surface=EGL_NO_SURFACE;
    ANativeWindow* window=nullptr;
    GLuint prog=0, camera=0, map=0, target=0, probe=0, fbo=0, vao=0;
    GLint matrixLoc, rectLoc, eyeLoc, passLoc, cursorLoc, srgbLoc;
    std::array<float,16> matrix{};
    std::array<float,4> rect{};
    float cx=-1,cy=-1;
    jobject previousMap=nullptr;
    bool hasFrame=false, hasMap=false;
    Browser(JNIEnv*,jobject,jobject);
    ~Browser();
    void initialize(jobject windowSurface,bool xr);
    void update();
    void paint(float eye,bool capture=false,bool srgb=false);
    void flatLoop();
    int mode() const { return env->GetIntField(host,modeField); }
    bool running() const { return env->CallBooleanMethod(host,alive) && !env->ExceptionCheck(); }
    void clear() const;
};
void runXR(Browser& browser);
