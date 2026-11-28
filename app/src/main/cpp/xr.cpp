#include "browser.hpp"
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <thread>

namespace {
constexpr auto type=XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
constexpr float width=2.4f,height=width*PanelH/PanelW,distance=2.0f;
constexpr XrPosef identity={{0,0,0,1},{0,0,0}};
void check(XrResult result,const char* operation) {
    if(XR_FAILED(result)) throw std::runtime_error(std::string(operation)+" (OpenXR "+std::to_string(result)+")");
}
XrVector3f cross(XrVector3f a,XrVector3f b) { return {a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x}; }
XrVector3f rotate(XrQuaternionf q,XrVector3f v) {
    XrVector3f a={q.x,q.y,q.z},t=cross(a,v),k=cross(a,t);
    return {v.x+2*(q.w*t.x+k.x),v.y+2*(q.w*t.y+k.y),v.z+2*(q.w*t.z+k.z)};
}
struct Hand { XrPath path{}; XrSpace space{}; bool valid=false; float u=-1,v=-1,trigger=0,scroll=0; };
class Theater {
public:
    explicit Theater(Browser& browser):b(browser) {}
    ~Theater() {
        for(auto& h:hands) if(h.space) xrDestroySpace(h.space);
        if(swap) xrDestroySwapchain(swap);
        if(head) xrDestroySpace(head);
        if(world) xrDestroySpace(world);
        if(session) xrDestroySession(session);
        if(actions) xrDestroyActionSet(actions);
        if(instance) xrDestroyInstance(instance);
    }
    void open();
    void loop();
private:
    Browser& b;
    XrInstance instance{}; XrSystemId system{}; XrSession session{};
    XrSpace head{},world{}; XrSwapchain swap{};
    XrActionSet actions{}; XrAction aim{},trigger{},scroll{}; Hand hands[2];
    int selected=1;
    std::vector<XrSwapchainImageOpenGLESKHR> images;
    bool srgb=false,started=false,visible=false,anchorValid=false,quit=false;
    XrPosef panel=identity;
    XrPath path(const std::string& name) {
        XrPath p; check(xrStringToPath(instance,name.c_str(),&p),"Resolve action path"); return p;
    }
    XrSpace space(XrReferenceSpaceType kind) {
        XrReferenceSpaceCreateInfo ci{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
        ci.referenceSpaceType=kind; ci.poseInReferenceSpace=identity;
        XrSpace result; check(xrCreateReferenceSpace(session,&ci,&result),"Create reference space"); return result;
    }
    XrAction action(const char* name,XrActionType kind) {
        XrPath paths[]={hands[0].path,hands[1].path};
        XrActionCreateInfo ci{XR_TYPE_ACTION_CREATE_INFO}; std::strcpy(ci.actionName,name); std::strcpy(ci.localizedActionName,name);
        ci.actionType=kind; ci.countSubactionPaths=2; ci.subactionPaths=paths;
        XrAction a; check(xrCreateAction(actions,&ci,&a),"Create input action"); return a;
    }
    void bindControllers();
    void events();
    void controllers(XrTime time,XrDuration period);
    void anchor(XrTime time);
    void frame();
};
void Theater::open() {
    JavaVM* vm=nullptr; b.env->GetJavaVM(&vm);
    PFN_xrInitializeLoaderKHR init=nullptr;
    check(xrGetInstanceProcAddr(XR_NULL_HANDLE,"xrInitializeLoaderKHR",(PFN_xrVoidFunction*)&init),"Find Android loader");
    XrLoaderInitInfoAndroidKHR li{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR}; li.applicationVM=vm; li.applicationContext=b.activity;
    check(init(reinterpret_cast<XrLoaderInitInfoBaseHeaderKHR*>(&li)),"Initialize Android loader");
    XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
    android.applicationVM=vm; android.applicationActivity=b.activity;
    const char* exts[]={XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME};
    XrInstanceCreateInfo ci{XR_TYPE_INSTANCE_CREATE_INFO}; ci.next=&android; ci.enabledExtensionCount=2; ci.enabledExtensionNames=exts;
    std::strcpy(ci.applicationInfo.applicationName,"StereoShift Browser"); ci.applicationInfo.applicationVersion=1;
    ci.applicationInfo.apiVersion=XR_MAKE_VERSION(1,0,34);
    check(xrCreateInstance(&ci,&instance),"Create XR instance");
    XrSystemGetInfo sys{XR_TYPE_SYSTEM_GET_INFO}; sys.formFactor=XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
    check(xrGetSystem(instance,&sys,&system),"Find headset");
    PFN_xrGetOpenGLESGraphicsRequirementsKHR req=nullptr;
    check(xrGetInstanceProcAddr(instance,"xrGetOpenGLESGraphicsRequirementsKHR",(PFN_xrVoidFunction*)&req),"Find GLES requirements");
    XrGraphicsRequirementsOpenGLESKHR version{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
    check(req(instance,system,&version),"Read headset graphics requirements");
    XrGraphicsBindingOpenGLESAndroidKHR graphics{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
    graphics.display=b.display; graphics.config=b.config; graphics.context=b.context;
    XrSessionCreateInfo si{XR_TYPE_SESSION_CREATE_INFO}; si.systemId=system; si.next=&graphics;
    check(xrCreateSession(instance,&si,&session),"Create XR session");
    world=space(XR_REFERENCE_SPACE_TYPE_LOCAL); head=space(XR_REFERENCE_SPACE_TYPE_VIEW);
    bindControllers();
    uint32_t count=0; check(xrEnumerateSwapchainFormats(session,0,&count,nullptr),"Count display formats");
    std::vector<int64_t> formats(count); check(xrEnumerateSwapchainFormats(session,count,&count,formats.data()),"Read display formats");
    auto supported=[&](int64_t f){return std::find(formats.begin(),formats.end(),f)!=formats.end();};
    srgb=!supported(GL_RGBA8);
    if(srgb && !supported(GL_SRGB8_ALPHA8)) throw std::runtime_error("No compatible XR color format");
    XrSwapchainCreateInfo sc{XR_TYPE_SWAPCHAIN_CREATE_INFO}; sc.format=srgb?GL_SRGB8_ALPHA8:GL_RGBA8;
    sc.usageFlags=XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT|XR_SWAPCHAIN_USAGE_SAMPLED_BIT; sc.sampleCount=1;
    sc.width=PanelW*2; sc.height=PanelH; sc.faceCount=1; sc.arraySize=1; sc.mipCount=1;
    check(xrCreateSwapchain(session,&sc,&swap),"Create stereo swapchain");
    check(xrEnumerateSwapchainImages(swap,0,&count,nullptr),"Count swapchain images");
    images.assign(count,{XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
    check(xrEnumerateSwapchainImages(swap,count,&count,(XrSwapchainImageBaseHeader*)images.data()),"Read swapchain images");
}
void Theater::bindControllers() {
    hands[0].path=path("/user/hand/left"); hands[1].path=path("/user/hand/right");
    XrActionSetCreateInfo ac{XR_TYPE_ACTION_SET_CREATE_INFO};
    std::strcpy(ac.actionSetName,"browser"); std::strcpy(ac.localizedActionSetName,"Browser");
    check(xrCreateActionSet(instance,&ac,&actions),"Create controller action set");
    aim=action("point",XR_ACTION_TYPE_POSE_INPUT); trigger=action("select",XR_ACTION_TYPE_FLOAT_INPUT); scroll=action("scroll",XR_ACTION_TYPE_FLOAT_INPUT);
    std::vector<XrActionSuggestedBinding> bindings;
    for(auto side:{"left","right"}) {
        auto root=std::string("/user/hand/")+side+"/input/";
        bindings.push_back({aim,path(root+"aim/pose")});
        bindings.push_back({trigger,path(root+"trigger/value")});
        bindings.push_back({scroll,path(root+"thumbstick/y")});
    }
    XrInteractionProfileSuggestedBinding bind{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
    bind.interactionProfile=path("/interaction_profiles/oculus/touch_controller");
    bind.countSuggestedBindings=bindings.size(); bind.suggestedBindings=bindings.data();
    check(xrSuggestInteractionProfileBindings(instance,&bind),"Bind Touch controllers");
    XrSessionActionSetsAttachInfo attach{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO}; attach.countActionSets=1; attach.actionSets=&actions;
    check(xrAttachSessionActionSets(session,&attach),"Attach controller actions");
    for(auto& h:hands) {
        XrActionSpaceCreateInfo pi{XR_TYPE_ACTION_SPACE_CREATE_INFO}; pi.action=aim; pi.subactionPath=h.path; pi.poseInActionSpace=identity;
        check(xrCreateActionSpace(session,&pi,&h.space),"Create controller ray");
    }
}
void Theater::events() {
    XrEventDataBuffer e{XR_TYPE_EVENT_DATA_BUFFER};
    while(xrPollEvent(instance,&e)==XR_SUCCESS) {
        if(e.type==XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING) quit=true;
        if(e.type==XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING) anchorValid=false;
        if(e.type==XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
            auto state=reinterpret_cast<XrEventDataSessionStateChanged*>(&e)->state;
            visible=state==XR_SESSION_STATE_FOCUSED;
            if(state==XR_SESSION_STATE_READY) {
                XrSessionBeginInfo begin{XR_TYPE_SESSION_BEGIN_INFO}; begin.primaryViewConfigurationType=type;
                check(xrBeginSession(session,&begin),"Begin XR session"); started=true;
            } else if(state==XR_SESSION_STATE_STOPPING) {
                check(xrEndSession(session),"End XR session"); started=false; anchorValid=false;
            } else if(state==XR_SESSION_STATE_EXITING || state==XR_SESSION_STATE_LOSS_PENDING) quit=true;
        }
        e={XR_TYPE_EVENT_DATA_BUFFER};
    }
}
void Theater::anchor(XrTime time) {
    if(anchorValid) return;
    XrSpaceLocation pose{XR_TYPE_SPACE_LOCATION};
    check(xrLocateSpace(head,world,time,&pose),"Locate viewer");
    constexpr auto needed=XR_SPACE_LOCATION_ORIENTATION_VALID_BIT|XR_SPACE_LOCATION_POSITION_VALID_BIT;
    if((pose.locationFlags&needed)!=needed) return;
    auto front=rotate(pose.pose.orientation,{0,0,-1});
    float yaw=std::atan2(-front.x,-front.z);
    panel.orientation={0,std::sin(yaw/2),0,std::cos(yaw/2)};
    auto offset=rotate(panel.orientation,{0,0,-distance}); auto p=pose.pose.position;
    panel.position={p.x+offset.x,p.y,p.z+offset.z}; anchorValid=true;
}
void Theater::controllers(XrTime time,XrDuration period) {
    XrActiveActionSet active{actions,XR_NULL_PATH};
    XrActionsSyncInfo sync{XR_TYPE_ACTIONS_SYNC_INFO}; sync.countActiveActionSets=1; sync.activeActionSets=&active;
    if(!visible || xrSyncActions(session,&sync)!=XR_SUCCESS) { b.env->CallVoidMethod(b.host,b.pointer,-1.f,-1.f,JNI_FALSE,0.f); return; }
    XrQuaternionf inv={-panel.orientation.x,-panel.orientation.y,-panel.orientation.z,panel.orientation.w};
    for(int i=0;i<2;i++) {
        auto& h=hands[i]; h.valid=false;
        XrActionStateGetInfo get{XR_TYPE_ACTION_STATE_GET_INFO}; get.subactionPath=h.path;
        XrActionStateFloat val{XR_TYPE_ACTION_STATE_FLOAT}; get.action=trigger;
        check(xrGetActionStateFloat(session,&get,&val),"Read trigger");
        float previous=h.trigger; h.trigger=val.isActive?val.currentState:0;
        if(previous<.5f && h.trigger>=.5f) selected=i;
        get.action=scroll; check(xrGetActionStateFloat(session,&get,&val),"Read thumbstick"); h.scroll=val.isActive?val.currentState:0;
        XrSpaceLocation loc{XR_TYPE_SPACE_LOCATION}; check(xrLocateSpace(h.space,world,time,&loc),"Locate controller");
        constexpr auto needed=XR_SPACE_LOCATION_POSITION_VALID_BIT|XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;
        if((loc.locationFlags&needed)!=needed) continue;
        auto p=loc.pose.position,c=panel.position;
        auto origin=rotate(inv,{p.x-c.x,p.y-c.y,p.z-c.z});
        auto ray=rotate(inv,rotate(loc.pose.orientation,{0,0,-1}));
        if(ray.z>=-.001f) continue;
        float t=-origin.z/ray.z;
        h.u=.5f+(origin.x+t*ray.x)/width; h.v=.5f-(origin.y+t*ray.y)/height;
        h.valid=t>0 && h.u>=0 && h.u<=1 && h.v>=0 && h.v<=1;
    }
    if(!hands[selected].valid && hands[1-selected].valid && hands[selected].trigger<.5f) selected=1-selected;
    auto& h=hands[selected];
    float pixels=std::abs(h.scroll)>.15f ? -h.scroll*850.f*std::min(.05f,float(period)*1e-9f):0.f;
    b.env->CallVoidMethod(b.host,b.pointer,h.valid?h.u:-1.f,h.valid?h.v:-1.f,(jboolean)(h.trigger>=.5f),pixels);
}
void Theater::frame() {
    XrFrameWaitInfo wait{XR_TYPE_FRAME_WAIT_INFO}; XrFrameState state{XR_TYPE_FRAME_STATE};
    check(xrWaitFrame(session,&wait,&state),"Wait for XR frame");
    XrFrameBeginInfo begin{XR_TYPE_FRAME_BEGIN_INFO}; check(xrBeginFrame(session,&begin),"Begin XR frame");
    XrCompositionLayerQuad quads[2]={{XR_TYPE_COMPOSITION_LAYER_QUAD},{XR_TYPE_COMPOSITION_LAYER_QUAD}};
    const XrCompositionLayerBaseHeader* layers[2]{};
    uint32_t count=0;
    if(state.shouldRender) {
        anchor(state.predictedDisplayTime);
        if(anchorValid) {
            controllers(state.predictedDisplayTime,state.predictedDisplayPeriod);
            b.update();
            XrSwapchainImageAcquireInfo acquire{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO}; uint32_t idx;
            check(xrAcquireSwapchainImage(swap,&acquire,&idx),"Acquire stereo image");
            XrSwapchainImageWaitInfo imageWait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO}; imageWait.timeout=XR_INFINITE_DURATION;
            check(xrWaitSwapchainImage(swap,&imageWait),"Wait for stereo image");
            glBindFramebuffer(GL_FRAMEBUFFER,b.target);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,images.at(idx).image,0);
            if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE) throw std::runtime_error("Invalid XR framebuffer");
            b.clear();
            for(int i=0;i<2;i++) {
                glViewport(i*PanelW,0,PanelW,PanelH); b.paint(i==0?-1:1,false,srgb);
                auto& q=quads[i]; q.space=world; q.pose=panel; q.size={width,height};
                q.eyeVisibility=i==0?XR_EYE_VISIBILITY_LEFT:XR_EYE_VISIBILITY_RIGHT;
                q.subImage.swapchain=swap; q.subImage.imageRect={{i*PanelW,0},{PanelW,PanelH}};
                layers[count++]=reinterpret_cast<XrCompositionLayerBaseHeader*>(&q);
            }
            glBindFramebuffer(GL_FRAMEBUFFER,0); glFlush();
            XrSwapchainImageReleaseInfo release{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
            check(xrReleaseSwapchainImage(swap,&release),"Release stereo image");
        }
    }
    XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO}; end.displayTime=state.predictedDisplayTime;
    end.environmentBlendMode=XR_ENVIRONMENT_BLEND_MODE_OPAQUE; end.layerCount=count; end.layers=layers;
    check(xrEndFrame(session,&end),"Submit stereo views");
}
void Theater::loop() {
    while(b.running() && !quit) { events(); if(started && !quit) frame(); else std::this_thread::sleep_for(std::chrono::milliseconds(12)); }
}
}
void runXR(Browser& browser) { Theater theater(browser); theater.open(); theater.loop(); }
