package app.stereoshift.quest;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import android.widget.*;
import org.json.JSONArray;
import java.util.Locale;

final class BrowserPanel extends Presentation {
    static final int W=1280, H=800, BAR=70;
    private final RenderHost host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root, keyboard;
    private final WebView web;
    private final EditText address;
    private final Button modeButton;
    private final TextView status;
    private final Typeface face;
    private final InputConnection[] webInput = {null};
    private boolean shift, keyboardForPage, disposed;
    private long touchStart;
    private float pointerX, pointerY;
    private int pageGeneration;
    private static final String MEDIA = """
        (() => {
          let best = null, area = 0;
          for (const el of document.querySelectorAll('img,video')) {
            const r=el.getBoundingClientRect(), l=Math.max(0,r.left), t=Math.max(0,r.top);
            const w=Math.min(innerWidth,r.right)-l, h=Math.min(innerHeight,r.bottom)-t;
            if(w<=0 || h<=0 || w*h<=area || getComputedStyle(el).visibility==='hidden') continue;
            const top=document.elementFromPoint(l+w/2,t+h/2);
            if(top!==el && !(top && el.contains(top))) continue;
            best=[l/innerWidth,t/innerHeight,(l+w)/innerWidth,(t+h)/innerHeight]; area=w*h;
          }
          return best;
        })()
        """;
    BrowserPanel(Context context, Display display, RenderHost host) {
        super(context,display);
        this.host=host;
        Context c=getContext();
        keyboard=new LinearLayout(c);
        face=Typeface.createFromAsset(c.getAssets(),"Barlow-Medium.ttf");
        root=new LinearLayout(c); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16,33,31));
        LinearLayout bar=new LinearLayout(c);
        bar.setPadding(12,9,12,9); bar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(bar,-1,BAR);
        Button home=button("Home", v -> webHome()); bar.addView(home);
        bar.addView(button("‹",v -> back())); bar.addView(button("›",v -> forward()));
        address=new EditText(c); address.setSingleLine();
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setShowSoftInputOnFocus(false); address.setTextSize(19); address.setTypeface(face);
        address.setTextColor(Color.WHITE); address.setHintTextColor(0xffa5beb1); address.setHint("Search or enter address");
        address.setPadding(16,0,10,0); address.setBackground(bg(0xff304841));
        bar.addView(address,new LinearLayout.LayoutParams(0,-1,1));
        address.setOnClickListener(v -> { showKeys(false); address.selectAll(); });
        address.setOnTouchListener((v,event) -> {
            if (keyboard.getVisibility()==View.VISIBLE && !keyboardForPage) return false;
            if (event.getActionMasked()==MotionEvent.ACTION_UP) address.performClick();
            return true;
        });
        address.setOnEditorActionListener((v,id,event) -> { navigate(); return true; });
        bar.addView(button("Go",v -> navigate()));
        modeButton=button("Flat",v -> setMode((host.mode+1)%3)); bar.addView(modeButton);
        status=new TextView(c); status.setTextColor(0xffc1d3c4); status.setTextSize(14);
        status.setGravity(Gravity.CENTER); status.setTypeface(face); bar.addView(status,118,-1);
        web=new WebView(c) {
            @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                InputConnection conn=super.onCreateInputConnection(info); webInput[0]=conn; return conn;
            }
        };
        web.setBackgroundColor(0xff122523); web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true); web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false); web.getSettings().setGeolocationEnabled(false);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req) {
                return !"https".equalsIgnoreCase(req.getUrl().getScheme());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req) {
                return LocalPages.serve(c.getAssets(),req);
            }
            @Override public void onPageStarted(WebView v,String url,android.graphics.Bitmap icon) {
                pageGeneration++;
                hideKeys(); address.setText(url); host.setRegion(null); host.depth.invalidate(); status.setText("Loading…");
            }
            @Override public void doUpdateVisitedHistory(WebView v,String url,boolean reload) { address.setText(url); }
            @Override public void onPageFinished(WebView v,String url) {
                status.setText(host.mode==0 ? "Ready" : "Finding depth"); updateRegion();
            }
        });
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        keyboard.setOrientation(LinearLayout.VERTICAL);
        keyboard.setPadding(96,6,96,6); keyboard.setBackgroundColor(0xff1d342e); keyboard.setVisibility(View.GONE);
        root.addView(keyboard,-1,-2); makeKeyboard();
        web.setOnTouchListener((v,event) -> {
            if(event.getAction()==MotionEvent.ACTION_UP) web.postDelayed(() -> web.evaluateJavascript(
                "Boolean(document.activeElement?.matches('input:not([type]),input[type=text],input[type=email],input[type=url],input[type=search],input[type=password],textarea,[contenteditable=true]'))",
                answer -> {if("true".equals(answer)) showKeys(true);}),120);
            return false;
        });
        setContentView(root); webHome(); ui.post(probe);
    }
    private GradientDrawable bg(int color) {
        var bg=new GradientDrawable(); bg.setCornerRadius(10); bg.setColor(color); return bg;
    }
    private Button button(String label,View.OnClickListener action) {
        Button b=new Button(getContext()); b.setAllCaps(false); b.setTypeface(face);
        b.setTextSize(19); b.setText(label); b.setMinWidth(52); b.setMinimumWidth(52);
        b.setPadding(13,2,13,2); b.setTextColor(0xffe3ecdc); b.setBackground(bg(0xff223d36));
        var p=new LinearLayout.LayoutParams(-2,48); p.setMargins(3,2,3,2); b.setLayoutParams(p);
        b.setOnClickListener(action); return b;
    }
    private void navigate() {
        String raw=address.getText().toString().trim();
        if(raw.isEmpty()) { webHome(); return; }
        String target;
        if(raw.contains("://")) {
            Uri uri=Uri.parse(raw);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null) {
                status.setText("HTTPS only"); return;
            }
            target=raw;
        } else if(raw.contains(".") && !raw.contains(" ")) target="https://"+raw;
        else target="https://duckduckgo.com/?q="+Uri.encode(raw);
        hideKeys(); web.loadUrl(target);
    }
    void back() { if(keyboard.getVisibility()==View.VISIBLE) hideKeys(); else if(web.canGoBack()) web.goBack(); }
    private void forward() { if(web.canGoForward()) web.goForward(); }
    private void webHome() { web.loadUrl(LocalPages.HOME); }
    void applyInitialMode(int value) { if(value!=0) setMode(value); }
    private void setMode(int mode) {
        host.mode=mode; host.depth.invalidate(); host.setRegion(null);
        modeButton.setText(new String[]{"Flat","Media 3D","Page 3D"}[mode]);
        modeButton.setTextColor(mode==0 ? 0xffe3ecdc : 0xff142b21);
        modeButton.setBackground(bg(mode==0 ? 0xff223d36 : 0xffaae8c6));
        status.setText(mode==0?"Ready":"Finding depth"); updateRegion();
    }
    void report(String message) { if (!disposed && host.mode!=0) status.setText(message); }
    private final Runnable probe=new Runnable() {
        public void run() { if(!disposed) { updateRegion(); ui.postDelayed(this,350); } }
    };
    private void updateRegion() {
        int mode=host.mode, generation=pageGeneration;
        if(mode==0 || web.getHeight()<1) return;
        float top=(float)web.getTop()/H, height=(float)web.getHeight()/H;
        if(mode==2) { host.setRegion(new float[]{0,top,1,top+height}); return; }
        web.evaluateJavascript(MEDIA, data -> {
            if(disposed || mode!=host.mode || generation!=pageGeneration) return;
            try {
                var a=new JSONArray(data);
                float x=(float)a.getDouble(0), y=(float)a.getDouble(1), r=(float)a.getDouble(2), b=(float)a.getDouble(3);
                if(!(0<=x && x<r && r<=1 && 0<=y && y<b && b<=1)) throw new IllegalArgumentException();
                host.setRegion(new float[]{x, top+y*height, r, top+b*height});
                if (host.depth.output()!=null) status.setText("Depth ready");
            } catch(Exception e) { host.setRegion(null); status.setText("No visible media"); }
        });
    }
    private void showKeys(boolean forPage) {
        keyboardForPage=forPage;
        if(forPage) webInput[0]=web.onCreateInputConnection(new EditorInfo());
        else address.requestFocus();
        keyboard.setVisibility(View.VISIBLE);
    }
    private void hideKeys() { keyboard.setVisibility(View.GONE); web.requestFocus(); }
    private void makeKeyboard() {
        keyboard.removeAllViews();
        String[] rows={"1234567890","qwertyuiop","asdfghjkl","zxcvbnm"};
        for(String chars:rows) {
            var row=new LinearLayout(getContext()); row.setGravity(Gravity.CENTER);
            keyboard.addView(row);
            for(char ch:chars.toCharArray()) {
                String key=String.valueOf(ch); if(shift) key=key.toUpperCase(Locale.ROOT);
                final String value=key; row.addView(button(key,v -> type(value)));
            }
        }
        var row=new LinearLayout(getContext()); row.setGravity(Gravity.CENTER); keyboard.addView(row);
        for(String key:new String[]{"Shift",".",":","/","-","@","Space","Delete","Enter","Close"})
            row.addView(button(key,v -> type(key)));
    }
    private void type(String key) {
        if(key.equals("Close")) { hideKeys(); return; }
        if(key.equals("Shift")) { shift=!shift; makeKeyboard(); return; }
        if(key.equals("Enter")) {
            if(!keyboardForPage) navigate();
            else { if(webInput[0]!=null) webInput[0].sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
                if(webInput[0]!=null) webInput[0].sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER)); hideKeys(); }
            return;
        }
        String text=key.equals("Space") ? " " : key;
        if(keyboardForPage) {
            if(webInput[0]==null) return;
            if(key.equals("Delete")) webInput[0].deleteSurroundingText(1,0); else webInput[0].commitText(text,1);
        } else {
            int a=Math.max(0,address.getSelectionStart()), b=Math.max(0,address.getSelectionEnd());
            int lo=Math.min(a,b), hi=Math.max(a,b);
            if(key.equals("Delete") && lo==hi) lo=Math.max(0,lo-1);
            String inserted=key.equals("Delete") ? "" : text;
            address.getText().replace(lo,hi,inserted);
            address.setSelection(lo+inserted.length());
        }
    }
    void pointer(float x,float y,int action) {
        long now=SystemClock.uptimeMillis(); if(action==MotionEvent.ACTION_DOWN) touchStart=now;
        pointerX=x*W; pointerY=y*H;
        MotionEvent e=MotionEvent.obtain(touchStart,now,action,pointerX,pointerY,0);
        root.dispatchTouchEvent(e); e.recycle();
    }
    void scroll(float delta) { web.scrollBy(0,Math.round(delta)); }
    void paused(boolean value) { if(value) web.onPause(); else web.onResume(); }
    void dispose() { disposed=true; ui.removeCallbacksAndMessages(null); web.stopLoading(); root.removeView(web); web.destroy(); dismiss(); }
}
