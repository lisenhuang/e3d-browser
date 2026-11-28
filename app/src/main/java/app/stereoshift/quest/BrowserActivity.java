package app.stereoshift.quest;

import android.app.*;
import android.os.Bundle;
import android.view.*;
import android.widget.TextView;

public final class BrowserActivity extends Activity implements SurfaceHolder.Callback {
    private RenderHost host;
    private SurfaceView surface;
    private boolean headset;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(5894);
        headset=getPackageManager().hasSystemFeature("android.hardware.vr.headtracking")
            || getPackageManager().hasSystemFeature("android.software.xr.api.openxr");
        surface=new SurfaceView(this); setContentView(surface); surface.getHolder().addCallback(this);
        surface.setOnTouchListener((v,e) -> {
            if(host==null || headset) return false;
            float width=v.getWidth(),height=v.getHeight();
            int eyes=host.mode==0?1:2;
            float cell=width/eyes, scale=Math.min(cell/BrowserPanel.W,height/BrowserPanel.H);
            float px=((e.getX()%cell)-(cell-scale*BrowserPanel.W)/2)/(scale*BrowserPanel.W);
            float py=(e.getY()-(height-scale*BrowserPanel.H)/2)/(scale*BrowserPanel.H);
            if(px<0 || px>1 || py<0 || py>1) return false;
            host.pointer(px,py,e.getActionMasked()); return true;
        });
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        host=new RenderHost(this,headset,0); host.start(holder.getSurface());
    }
    @Override public void surfaceChanged(SurfaceHolder h,int f,int w,int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { if(host!=null) { host.stop(); host=null; } }
    @Override public void onBackPressed() { if(host!=null) host.back(); else super.onBackPressed(); }
    @Override protected void onPause() { super.onPause(); if(host!=null) host.pause(true); }
    @Override protected void onResume() { super.onResume(); if(host!=null) host.pause(false); }
    void reportError(RenderHost source,String msg) {
        if(host!=source || isFinishing()) return;
        var label=new TextView(this); label.setPadding(36,36,36,36);
        label.setText("StereoShift could not start the display.\n\n"+msg); setContentView(label);
    }
}
