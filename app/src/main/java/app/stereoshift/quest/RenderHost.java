package app.stereoshift.quest;

import android.app.*;
import android.graphics.SurfaceTexture;
import android.hardware.display.*;
import android.os.*;
import android.view.*;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns the producer surface for one EGL/render-thread lifetime. */
final class RenderHost {
    static { System.loadLibrary("stereoshift"); }
    final BrowserActivity activity;
    final DepthEngine depth;
    final Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean alive=true, paused;
    volatile int mode;
    private volatile float[] region;
    private long lastSample;
    private final AtomicBoolean fresh=new AtomicBoolean();
    private final float[] transform=new float[16];
    private SurfaceTexture texture;
    private Surface producer;
    private VirtualDisplay display;
    private BrowserPanel panel;
    private boolean hasFrame;
    private final boolean headset;
    private boolean triggered;
    private long lastMove;
    float cursorX=-1,cursorY=-1;
    private final int initialMode;
    RenderHost(BrowserActivity activity,boolean headset,int initialMode) {
        this.activity=activity; this.headset=headset; this.initialMode=initialMode;
        depth=new DepthEngine(activity,msg -> ui.post(() -> { if(panel!=null) panel.report(msg); }));
    }
    native void run(Surface window,boolean headset,BrowserActivity activity);
    void start(Surface window) {
        new Thread(() -> {
            try { run(window,headset,activity); }
            finally {
                ui.post(() -> {
                    if(panel!=null) { panel.dispose(); panel=null; }
                    if(display!=null) { display.release(); display=null; }
                    if(producer!=null) producer.release();
                    if(texture!=null) texture.release();
                });
                depth.close();
            }
        },"StereoShift display").start();
    }
    // Invoked on the GL thread with its context current. UI presentation stays on the main thread.
    void attachTexture(int id) {
        texture=new SurfaceTexture(id); texture.setDefaultBufferSize(BrowserPanel.W,BrowserPanel.H);
        texture.setOnFrameAvailableListener(t -> fresh.set(true),ui);
        producer=new Surface(texture);
        ui.post(() -> {
            if(!alive) return;
            try {
                var manager=activity.getSystemService(DisplayManager.class);
                display=manager.createVirtualDisplay("StereoShift panel",BrowserPanel.W,BrowserPanel.H,160,producer,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
                if(display==null) throw new IllegalStateException("Browser display unavailable");
                panel=new BrowserPanel(activity,display.getDisplay(),this);
                panel.show(); panel.applyInitialMode(initialMode);
            } catch(RuntimeException e) { error(e.toString()); alive=false; }
        });
    }
    float[] frameTransform() {
        if(fresh.getAndSet(false)) { texture.updateTexImage(); texture.getTransformMatrix(transform); hasFrame=true; }
        return hasFrame ? transform : null;
    }
    synchronized void setRegion(float[] next) {
        float[] prev=region;
        boolean changed=(prev==null)!=(next==null);
        if(prev!=null && next!=null) for(int i=0;i<4;i++) changed |= Math.abs(prev[i]-next[i])>.04f;
        if(changed) depth.invalidate();
        region=next;
    }
    float[] bounds() { return region; }
    ByteBuffer sampleBuffer() {
        long now=SystemClock.uptimeMillis();
        if(mode==0 || region==null || now-lastSample<90) return null;
        var buf=depth.input(); if(buf!=null) lastSample=now; return buf;
    }
    void sampleDone() { depth.submit(); }
    ByteBuffer depthMap() { return depth.output(); }
    boolean active() { return alive && !Thread.currentThread().isInterrupted(); }
    void error(String msg) { android.util.Log.e("StereoShift",msg); ui.post(() -> activity.reportError(this,msg)); }
    void input(float x,float y,boolean down,float scroll) {
        boolean valid=x>=0 && x<=1 && y>=0 && y<=1;
        float oldX=cursorX,oldY=cursorY; cursorX=valid?x:-1; cursorY=valid?y:-1;
        if(down!=triggered) {
            if(valid || triggered) pointer(valid?x:Math.max(0,oldX),valid?y:Math.max(0,oldY),
                valid?(down?MotionEvent.ACTION_DOWN:MotionEvent.ACTION_UP):MotionEvent.ACTION_CANCEL);
            triggered=down && valid;
        } else if(down && valid && SystemClock.uptimeMillis()-lastMove>16) {
            pointer(x,y,MotionEvent.ACTION_MOVE); lastMove=SystemClock.uptimeMillis();
        }
        if(valid && Math.abs(scroll)>1) ui.post(() -> { if(panel!=null) panel.scroll(scroll); });
    }
    void pointer(float x,float y,int action) { ui.post(() -> { if(alive && panel!=null) panel.pointer(x,y,action); }); }
    void back() { if(panel!=null) panel.back(); }
    void pause(boolean pause) { paused=pause; if(panel!=null) panel.paused(pause); }
    void stop() { alive=false; }
}
