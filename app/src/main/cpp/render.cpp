#include "browser.hpp"
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <thread>
#include <memory>

namespace {
const char* vertex=R"(#version 300 es
out vec2 uv;
void main() {
    vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
    uv=vec2(p.x,1.-p.y);
    gl_Position=vec4(p*2.-1.,0.,1.);
})";
const char* fragment=R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES page;
uniform sampler2D depthMap;
uniform mat4 transform;
uniform vec4 region;
uniform vec2 cursor;
uniform float eye;
uniform int capture,linearOutput;
in vec2 uv;
out vec4 color;
float depthAt(vec2 p) {
    return texture(depthMap,clamp((p-region.xy)/max(region.zw-region.xy,vec2(.001)),0.,1.)).r;
}
void main() {
    vec2 p=uv;
    if(capture==1) {
        // glReadPixels starts at the bottom row. Feed the network its top row first.
        p=mix(region.xy,region.zw,vec2(uv.x,1.-uv.y));
    } else if(eye!=0. && all(greaterThanEqual(p,region.xy)) && all(lessThanEqual(p,region.zw))) {
        float width=region.z-region.x;
        float amplitude=.009*width;
        float d=depthAt(p)-.45;
        // Refine the inverse mapping around the convergence plane.
        for(int i=0;i<3;i++) d=depthAt(p+vec2(eye*amplitude*d,0.))-.45;
        p.x=clamp(p.x+eye*amplitude*d,region.x,region.z);
    }
    vec2 sampleUV=(transform*vec4(p.x,1.-p.y,0.,1.)).xy;
    vec3 rgb=texture(page,sampleUV).rgb;
    if(capture==0 && cursor.x>=0.) {
        float dist=length((uv-cursor)*vec2(1280.,800.));
        rgb=mix(rgb,vec3(.03,.08,.07),1.-smoothstep(4.,6.,dist));
        rgb=mix(rgb,vec3(.74,1.,.86),1.-smoothstep(2.,4.,dist));
    }
    if(linearOutput==1) rgb=mix(rgb/12.92,pow((rgb+.055)/1.055,vec3(2.4)),step(vec3(.04045),rgb));
    color=vec4(rgb,1.);
})";
void require(bool ok,const char* message) { if(!ok) throw std::runtime_error(message); }
GLuint shader(GLenum type,const char* source) {
    GLuint result=glCreateShader(type); glShaderSource(result,1,&source,nullptr); glCompileShader(result);
    GLint ok; glGetShaderiv(result,GL_COMPILE_STATUS,&ok);
    if(!ok) { char log[2048]{}; glGetShaderInfoLog(result,sizeof(log),nullptr,log); throw std::runtime_error(log); }
    return result;
}
void filtering(GLenum target) {
    glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR); glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
    glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE); glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
}
}
Browser::Browser(JNIEnv* e,jobject h,jobject a):env(e),host(h),activity(a),cls(e->GetObjectClass(h)) {
    auto method=[&](const char* name,const char* sig){return env->GetMethodID(cls,name,sig);};
    alive=method("active","()Z"); attach=method("attachTexture","(I)V"); transform=method("frameTransform","()[F");
    bounds=method("bounds","()[F"); sample=method("sampleBuffer","()Ljava/nio/ByteBuffer;");
    submit=method("sampleDone","()V"); output=method("depthMap","()Ljava/nio/ByteBuffer;");
    pointer=method("input","(FFZF)V"); error=method("error","(Ljava/lang/String;)V");
    modeField=env->GetFieldID(cls,"mode","I"); pausedField=env->GetFieldID(cls,"paused","Z");
    cursorX=env->GetFieldID(cls,"cursorX","F"); cursorY=env->GetFieldID(cls,"cursorY","F");
}
Browser::~Browser() {
    if(previousMap) env->DeleteGlobalRef(previousMap);
    if(display!=EGL_NO_DISPLAY) {
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
        if(surface!=EGL_NO_SURFACE) eglDestroySurface(display,surface);
        if(context!=EGL_NO_CONTEXT) eglDestroyContext(display,context);
        eglTerminate(display);
    }
    if(window) ANativeWindow_release(window);
}
void Browser::initialize(jobject nativeSurface,bool xr) {
    display=eglGetDisplay(EGL_DEFAULT_DISPLAY); require(eglInitialize(display,nullptr,nullptr),"EGL unavailable");
    const EGLint attribs[]={EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT,EGL_SURFACE_TYPE,EGL_PBUFFER_BIT|EGL_WINDOW_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
    EGLint count=0; require(eglChooseConfig(display,attribs,&config,1,&count)&&count,"Compatible EGL config unavailable");
    const EGLint version[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE}; context=eglCreateContext(display,config,EGL_NO_CONTEXT,version);
    if(xr) { const EGLint p[]={EGL_WIDTH,16,EGL_HEIGHT,16,EGL_NONE}; surface=eglCreatePbufferSurface(display,config,p); }
    else { window=ANativeWindow_fromSurface(env,nativeSurface); surface=eglCreateWindowSurface(display,config,window,nullptr); }
    require(eglMakeCurrent(display,surface,surface,context),"Could not activate GLES 3");
    GLuint vs=shader(GL_VERTEX_SHADER,vertex),fs=shader(GL_FRAGMENT_SHADER,fragment); prog=glCreateProgram();
    glAttachShader(prog,vs); glAttachShader(prog,fs); glLinkProgram(prog);
    GLint ok; glGetProgramiv(prog,GL_LINK_STATUS,&ok); require(ok,"Could not link the stereo shader");
    glDeleteShader(vs); glDeleteShader(fs); glUseProgram(prog);
    auto loc=[&](const char* name){return glGetUniformLocation(prog,name);};
    matrixLoc=loc("transform"); rectLoc=loc("region"); eyeLoc=loc("eye"); passLoc=loc("capture"); cursorLoc=loc("cursor"); srgbLoc=loc("linearOutput");
    glUniform1i(loc("page"),0); glUniform1i(loc("depthMap"),1);
    glGenVertexArrays(1,&vao); glBindVertexArray(vao); glGenFramebuffers(1,&target); glGenFramebuffers(1,&fbo);
    glGenTextures(1,&camera); glBindTexture(GL_TEXTURE_EXTERNAL_OES,camera); filtering(GL_TEXTURE_EXTERNAL_OES);
    glGenTextures(1,&map); glBindTexture(GL_TEXTURE_2D,map); filtering(GL_TEXTURE_2D);
    glTexStorage2D(GL_TEXTURE_2D,1,GL_R8,DepthW,DepthH);
    glGenTextures(1,&probe); glBindTexture(GL_TEXTURE_2D,probe); filtering(GL_TEXTURE_2D);
    glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,DepthW,DepthH); glBindFramebuffer(GL_FRAMEBUFFER,fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,probe,0);
    require(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"Depth input framebuffer unavailable");
    glBindFramebuffer(GL_FRAMEBUFFER,0); env->CallVoidMethod(host,attach,(jint)camera);
}
void Browser::update() {
    if(env->PushLocalFrame(12)<0) throw std::runtime_error("Render thread exhausted JNI references");
    auto m=(jfloatArray)env->CallObjectMethod(host,transform); hasFrame=m!=nullptr;
    if(m) env->GetFloatArrayRegion(m,0,16,matrix.data());
    auto r=(jfloatArray)env->CallObjectMethod(host,bounds);
    if(r) env->GetFloatArrayRegion(r,0,4,rect.data()); else rect={0,0,0,0};
    cx=env->GetFloatField(host,cursorX); cy=env->GetFloatField(host,cursorY);
    jobject data=env->CallObjectMethod(host,output); hasMap=data!=nullptr && r;
    if(data && !env->IsSameObject(data,previousMap)) {
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D,map);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,DepthW,DepthH,GL_RED,GL_UNSIGNED_BYTE,env->GetDirectBufferAddress(data));
        if(previousMap) env->DeleteGlobalRef(previousMap);
        previousMap=env->NewGlobalRef(data);
    }
    if(hasFrame && r) {
        jobject input=env->CallObjectMethod(host,sample);
        if(input) {
            glBindFramebuffer(GL_FRAMEBUFFER,fbo); glViewport(0,0,DepthW,DepthH); paint(0,true);
            glReadPixels(0,0,DepthW,DepthH,GL_RGBA,GL_UNSIGNED_BYTE,env->GetDirectBufferAddress(input));
            env->CallVoidMethod(host,submit); glBindFramebuffer(GL_FRAMEBUFFER,0);
        }
    }
    env->PopLocalFrame(nullptr);
}
void Browser::clear() const { glClearColor(.025f,.045f,.04f,1.f); glClear(GL_COLOR_BUFFER_BIT); }
void Browser::paint(float eye,bool capture,bool srgb) {
    if(!hasFrame) return;
    glUseProgram(prog); glBindVertexArray(vao); glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_EXTERNAL_OES,camera);
    glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D,map);
    glUniformMatrix4fv(matrixLoc,1,GL_FALSE,matrix.data()); glUniform4fv(rectLoc,1,rect.data());
    glUniform1f(eyeLoc,hasMap?eye:0); glUniform1i(passLoc,capture); glUniform1i(srgbLoc,srgb);
    glUniform2f(cursorLoc,cx,cy); glDrawArrays(GL_TRIANGLES,0,3);
}
void Browser::flatLoop() {
    eglSwapInterval(display,1);
    while(running()) {
        if(env->GetBooleanField(host,pausedField)) { std::this_thread::sleep_for(std::chrono::milliseconds(32)); continue; }
        update(); if(env->ExceptionCheck()) return;
        int w=0,h=0; eglQuerySurface(display,surface,EGL_WIDTH,&w); eglQuerySurface(display,surface,EGL_HEIGHT,&h);
        glBindFramebuffer(GL_FRAMEBUFFER,0); clear(); int eyes=mode()==0?1:2;
        float cell=float(w)/eyes,scale=std::min(cell/PanelW,float(h)/PanelH);
        int pw=int(PanelW*scale),ph=int(PanelH*scale);
        for(int i=0;i<eyes;i++) { glViewport(int(cell*i+(cell-pw)/2),(h-ph)/2,pw,ph); paint(eyes==1?0:(i==0?-1:1)); }
        if(!eglSwapBuffers(display,surface)) break;
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_stereoshift_quest_RenderHost_run(JNIEnv* env,jobject host,jobject surface,jboolean headset,jobject activity) {
    Browser b(env,host,activity);
    try { b.initialize(surface,headset); if(headset) runXR(b); else b.flatLoop(); }
    catch(const std::exception& e) {
        __android_log_print(ANDROID_LOG_ERROR,"StereoShift","%s",e.what());
        if(!env->ExceptionCheck()) { jstring msg=env->NewStringUTF(e.what()); env->CallVoidMethod(host,b.error,msg); }
    }
}
