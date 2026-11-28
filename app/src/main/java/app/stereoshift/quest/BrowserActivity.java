package app.stereoshift.quest;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public final class BrowserActivity extends Activity {
  private static final int BASE = 0xff14171c,
      BAR = 0xff232830,
      FIELD = 0xff323840,
      TEXT = 0xffedf1f7,
      MUTED = 0xffaeb9c7,
      BLUE = 0xff90bdff;
  private static final String SAMPLE = LocalPages.HOME + "sample.html";
  private final ArrayList<Tab> tabs = new ArrayList<>();

  private class Tab {
    WebView web;
    String title = "New tab", url = LocalPages.HOME;
    boolean loading, deferred;
  }

  private Tab selected;
  private FrameLayout viewport;
  private LinearLayout tabrow, toolbar, root, findBar;
  private HorizontalScrollView strip;
  private EditText address, findText;
  private ImageView originIcon;
  private ImageButton back, forward, reload, bookmark, stereo, more;
  private ProgressBar progress;
  private InlineStereo inline;
  private DepthEngine engine;
  private SharedPreferences prefs;
  private boolean diagnostic,
      onDevice,
      enabled,
      resumed,
      unavailable,
      surfaceReady,
      editing,
      narrow;
  private String script;
  private ValueCallback<Uri[]> files;
  private WebChromeClient.CustomViewCallback fullCallback;
  private View fullView;
  private final LinkedHashMap<String, String> bookmarks = new LinkedHashMap<>(),
      history = new LinkedHashMap<>();

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    prefs = getSharedPreferences("browser", MODE_PRIVATE);
    engine = new DepthEngine(this);
    try (var in = getAssets().open("media-regions.js")) {
      script = new String(LocalPages.readBytes(in), java.nio.charset.StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException("Missing media detector", e);
    }
    onDevice = HorizonStereo.available();
    diagnostic =
        BuildConfig.DEBUG
            && !onDevice
            && Intent.ACTION_MAIN.equals(getIntent().getAction())
            && (getIntent().getBooleanExtra("e3d.test.packed", false)
                || getIntent().getBooleanExtra("pane.test.packed", false));
    enabled = prefs.getBoolean("inline", true);
    readMap("bookmarks", bookmarks);
    readMap("history", history);
    getWindow().setStatusBarColor(BASE);
    getWindow().setNavigationBarColor(BASE);
    root = column();
    root.setFocusableInTouchMode(true);
    root.setBackgroundColor(BAR);
    LinearLayout top = row(BASE);
    top.setPadding(dp(6), 0, dp(4), 0);
    strip = new HorizontalScrollView(this);
    strip.setHorizontalScrollBarEnabled(false);
    tabrow = row(BASE);
    strip.addView(tabrow);
    top.addView(strip, new LinearLayout.LayoutParams(0, dp(40), 1));
    top.addView(icon(R.drawable.ic_plus, "New tab", v -> addTab(LocalPages.HOME)), dp(42), dp(40));
    root.addView(top);
    toolbar = row(BAR);
    toolbar.setPadding(dp(4), dp(3), dp(4), dp(3));
    root.addView(toolbar, -1, dp(50));
    back = tool(R.drawable.ic_back, "Back", v -> back());
    forward =
        tool(
            R.drawable.ic_forward,
            "Forward",
            v -> {
              if (selected.web.canGoForward()) selected.web.goForward();
            });
    reload =
        tool(
            R.drawable.ic_reload,
            "Reload",
            v -> {
              if (selected.loading) selected.web.stopLoading();
              else selected.web.reload();
            });
    LinearLayout field = row(FIELD);
    field.setBackground(shape(FIELD, 23));
    field.setPadding(dp(10), 0, dp(5), 0);
    originIcon = new ImageView(this);
    originIcon.setImageResource(R.drawable.ic_search);
    originIcon.setColorFilter(MUTED);
    field.addView(originIcon, dp(17), dp(17));
    address = new EditText(this);
    address.setSingleLine(true);
    address.setSelectAllOnFocus(true);
    address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    address.setTextSize(15);
    address.setTextColor(TEXT);
    address.setHintTextColor(MUTED);
    address.setHint("Search or enter address");
    address.setContentDescription("Address and search");
    address.setBackgroundColor(Color.TRANSPARENT);
    address.setPadding(dp(8), 0, dp(5), 0);
    address.setOnFocusChangeListener(
        (v, f) -> {
          editing = f;
          if (!f) sync();
        });
    address.setOnEditorActionListener(
        (v, id, event) -> {
          if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
          navigate(address.getText().toString());
          return true;
        });
    field.addView(address, new LinearLayout.LayoutParams(0, -1, 1));
    bookmark = icon(R.drawable.ic_star, "Save bookmark", v -> toggleBookmark());
    field.addView(bookmark, dp(34), -1);
    toolbar.addView(field, new LinearLayout.LayoutParams(0, dp(39), 1));
    stereo = tool(R.drawable.ic_layers, "Window 3D", v -> toggleStereo());
    more = tool(R.drawable.ic_more, "Browser menu", v -> menu());
    progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    progress.setMax(100);
    root.addView(progress, -1, dp(2));
    findBar = row(BAR);
    findBar.setVisibility(View.GONE);
    findBar.setPadding(dp(12), 0, 0, 0);
    findText = new EditText(this);
    findText.setSingleLine(true);
    findText.setHint("Find in page");
    findText.setTextSize(15);
    findText.setTextColor(TEXT);
    findText.setHintTextColor(MUTED);
    findBar.addView(findText, new LinearLayout.LayoutParams(0, dp(42), 1));
    findBar.addView(icon(R.drawable.ic_forward, "Next match", v -> find()), dp(42), dp(42));
    findBar.addView(icon(R.drawable.ic_close, "Close find", v -> closeFind()), dp(42), dp(42));
    root.addView(findBar);
    findText.setOnEditorActionListener(
        (v, id, ev) -> {
          find();
          return true;
        });
    viewport = new FrameLayout(this);
    root.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
    setContentView(root);
    root.addOnLayoutChangeListener(
        (v, l, t, r, b, ol, ot, or, ob) -> {
          boolean compact = r - l < dp(580);
          if (compact != narrow) {
            narrow = compact;
            forward.setVisibility(compact ? View.GONE : View.VISIBLE);
            bookmark.setVisibility(compact ? View.GONE : View.VISIBLE);
          }
        });
    String requested = externalUrl(getIntent());
    restoreTabs();
    if (requested != null) addTab(requested);
    root.requestFocus();
  }

  private String externalUrl(Intent intent) {
    if (!Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return null;
    return isWeb(intent.getData()) ? intent.getDataString() : null;
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    String u = externalUrl(i);
    if (u != null) addTab(u);
  }

  static boolean isWeb(Uri uri) {
    return uri != null
        && uri.getHost() != null
        && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
  }

  private int dp(float n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private GradientDrawable shape(int color, int radius) {
    var s = new GradientDrawable();
    s.setColor(color);
    s.setCornerRadius(dp(radius));
    return s;
  }

  private LinearLayout column() {
    var v = new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  private LinearLayout row(int color) {
    var v = new LinearLayout(this);
    v.setGravity(Gravity.CENTER_VERTICAL);
    v.setBackgroundColor(color);
    return v;
  }

  private ImageButton icon(int id, String label, View.OnClickListener click) {
    ImageButton v = new ImageButton(this);
    v.setImageResource(id);
    v.setContentDescription(label);
    v.setTooltipText(label);
    v.setScaleType(ImageView.ScaleType.CENTER);
    v.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x446680a4), null, shape(Color.WHITE, 20)));
    v.setColorFilter(TEXT);
    v.setPadding(0, 0, 0, 0);
    v.setOnClickListener(click);
    return v;
  }

  private ImageButton tool(int image, String label, View.OnClickListener click) {
    var b = icon(image, label, click);
    toolbar.addView(b, dp(39), -1);
    return b;
  }

  private void addTab(String url) {
    Tab tab = createTab(url);
    select(tab);
    tab.web.loadUrl(url);
  }

  @SuppressWarnings("SetJavaScriptEnabled")
  private Tab createTab(String url) {
    Tab tab = new Tab();
    tab.url = url;
    tab.title = titleFor(url);
    WebView w = new WebView(this);
    tab.web = w;
    tabs.add(tab);
    w.setBackgroundColor(BASE);
    var s = w.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setGeolocationEnabled(false);
    s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
    s.setBuiltInZoomControls(true);
    s.setDisplayZoomControls(false);
    s.setUseWideViewPort(true);
    s.setLoadWithOverviewMode(true);
    s.setSupportMultipleWindows(true);
    CookieManager.getInstance().setAcceptThirdPartyCookies(w, false);
    w.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return !isWeb(r.getUrl());
          }

          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            return LocalPages.serve(getAssets(), r);
          }

          @Override
          public void onPageStarted(WebView v, String url, Bitmap fav) {
            tab.url = url;
            tab.loading = true;
            if (tab == selected) {
              if (inline != null) inline.newDocument();
              sync();
            }
          }

          @Override
          public void doUpdateVisitedHistory(WebView v, String url, boolean re) {
            tab.url = url;
            if (tab == selected) sync();
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            tab.loading = false;
            if (url != null) tab.url = url;
            if (isWeb(Uri.parse(tab.url)) && !LocalPages.local(Uri.parse(tab.url))) {
              history.remove(tab.url);
              history.put(tab.url, tab.title);
              while (history.size() > 150) history.remove(history.keySet().iterator().next());
              writeMap("history", history);
            }
            if (tab == selected) sync();
            saveTabs();
          }
        });
    w.setWebChromeClient(
        new WebChromeClient() {
          @Override
          public void onReceivedTitle(WebView v, String title) {
            tab.title = title == null ? titleFor(tab.url) : title;
            drawTabs();
          }

          @Override
          public void onProgressChanged(WebView v, int n) {
            if (tab == selected) {
              progress.setProgress(n);
              progress.setAlpha(n < 100 ? 1 : 0);
            }
          }

          @Override
          public boolean onCreateWindow(
              WebView v, boolean dialog, boolean gesture, android.os.Message result) {
            if (!gesture) return false;
            Tab next = createTab(LocalPages.HOME);
            select(next);
            ((WebView.WebViewTransport) result.obj).setWebView(next.web);
            result.sendToTarget();
            return true;
          }

          @Override
          public void onCloseWindow(WebView v) {
            close(tab);
          }

          @Override
          public boolean onShowFileChooser(
              WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (files != null) files.onReceiveValue(null);
            files = callback;
            try {
              startActivityForResult(params.createIntent(), 42);
              return true;
            } catch (ActivityNotFoundException e) {
              files = null;
              return false;
            }
          }

          @Override
          public void onShowCustomView(View view, CustomViewCallback cb) {
            if (tab != selected || fullView != null) {
              cb.onCustomViewHidden();
              return;
            }
            stopStereo();
            fullView = view;
            sync();
            fullCallback = cb;
            viewport.addView(view, new FrameLayout.LayoutParams(-1, -1));
          }

          @Override
          public void onHideCustomView() {
            exitPlayer();
          }
        });
    w.setOnScrollChangeListener(
        (v, x, y, ox, oy) -> {
          if (tab == selected && inline != null) inline.scrolled();
        });
    return tab;
  }

  private void select(Tab tab) {
    if (selected == tab) return;
    exitPlayer();
    stopStereo();
    closeFind();
    if (selected != null) {
      selected.web.onPause();
      viewport.removeView(selected.web);
    }
    selected = tab;
    viewport.addView(tab.web, 0, new FrameLayout.LayoutParams(-1, -1));
    tab.web.onResume();
    if (tab.deferred) {
      tab.deferred = false;
      tab.web.loadUrl(tab.url);
    }
    hideIme();
    root.requestFocus();
    sync();
    drawTabs();
    startStereo();
    saveTabs();
  }

  private void close(Tab tab) {
    int idx = tabs.indexOf(tab);
    if (idx < 0) return;
    boolean active = tab == selected;
    tabs.remove(idx);
    if (active) {
      exitPlayer();
      stopStereo();
      viewport.removeView(tab.web);
      selected = null;
    }
    tab.web.stopLoading();
    tab.web.destroy();
    if (tabs.isEmpty()) addTab(LocalPages.HOME);
    else if (active) select(tabs.get(Math.min(idx, tabs.size() - 1)));
    else drawTabs();
    saveTabs();
  }

  private void drawTabs() {
    tabrow.removeAllViews();
    View active = null;
    for (Tab t : tabs) {
      boolean current = selected == t;
      LinearLayout chip = row(current ? BAR : BASE);
      chip.setBackground(shape(current ? BAR : BASE, 9));
      chip.setGravity(Gravity.CENTER_VERTICAL);
      TextView label = new TextView(this);
      label.setText(t.title);
      label.setTextColor(current ? TEXT : MUTED);
      label.setTextSize(13);
      label.setSingleLine(true);
      label.setEllipsize(android.text.TextUtils.TruncateAt.END);
      label.setGravity(Gravity.CENTER_VERTICAL);
      label.setPadding(dp(13), 0, 0, 0);
      chip.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
      chip.addView(icon(R.drawable.ic_close, "Close " + t.title, v -> close(t)), dp(31), -1);
      chip.setOnClickListener(v -> select(t));
      chip.setContentDescription("Tab: " + t.title);
      var lp = new LinearLayout.LayoutParams(dp(156), dp(34));
      lp.setMargins(dp(2), dp(4), 0, 0);
      tabrow.addView(chip, lp);
      if (current) active = chip;
    }
    View focused = active;
    if (focused != null)
      strip.post(
          () -> {
            if (focused.getRight() > strip.getScrollX() + strip.getWidth())
              strip.smoothScrollTo(focused.getRight() - strip.getWidth(), 0);
            else if (focused.getLeft() < strip.getScrollX())
              strip.smoothScrollTo(focused.getLeft(), 0);
          });
  }

  private void sync() {
    if (selected == null || address == null) return;
    String u = selected.url;
    boolean home = LocalPages.matchesPath(u, "/");
    if (!editing)
      address.setText(home ? "" : LocalPages.matchesPath(u, "/sample.html") ? "e3d://sample" : u);
    originIcon.setImageResource(
        home
            ? R.drawable.ic_search
            : (LocalPages.local(Uri.parse(u))
                ? R.drawable.ic_home
                : u.startsWith("https:") ? R.drawable.ic_lock : R.drawable.ic_globe));
    back.setEnabled(selected.web.canGoBack());
    back.setAlpha(back.isEnabled() ? 1f : .38f);
    forward.setEnabled(selected.web.canGoForward());
    forward.setAlpha(forward.isEnabled() ? 1f : .38f);
    reload.setImageResource(selected.loading ? R.drawable.ic_close : R.drawable.ic_reload);
    reload.setContentDescription(selected.loading ? "Stop loading" : "Reload");
    bookmark.setColorFilter(bookmarks.containsKey(u) ? BLUE : TEXT);
    stereo.setColorFilter(surfaceReady ? BLUE : MUTED);
    String status = window3DStatus();
    stereo.setContentDescription(status);
    stereo.setTooltipText(status);
  }

  private String titleFor(String url) {
    if (LocalPages.matchesPath(url, "/")) return "New tab";
    String h = Uri.parse(url).getHost();
    return h == null ? "Tab" : h;
  }

  private void navigate(String input) {
    String raw = input.trim();
    if (raw.isEmpty()) return;
    Uri uri = Uri.parse(raw);
    String target;
    if (raw.equalsIgnoreCase("e3d://sample") || raw.equalsIgnoreCase("pane://sample"))
      target = SAMPLE;
    else if (raw.equalsIgnoreCase("e3d://newtab") || raw.equalsIgnoreCase("pane://newtab"))
      target = LocalPages.HOME;
    else if (isWeb(uri)) target = raw;
    else if (raw.contains("://")
        || raw.matches("(?i)^(javascript|data|file|content|intent|about):.*")) {
      toast("Enter a web address or search term");
      return;
    } else if (!raw.contains(" ") && (raw.contains(".") || raw.equals("localhost")))
      target = "https://" + raw;
    else target = "https://duckduckgo.com/?q=" + Uri.encode(raw);
    hideIme();
    root.requestFocus();
    selected.web.loadUrl(target);
  }

  private void back() {
    if (fullView != null) {
      exitPlayer();
      return;
    }
    if (findBar.getVisibility() == View.VISIBLE) {
      closeFind();
      return;
    }
    if (selected.web.canGoBack()) selected.web.goBack();
  }

  @Override
  public void onBackPressed() {
    if (fullView != null || findBar.getVisibility() == View.VISIBLE || selected.web.canGoBack())
      back();
    else if (tabs.size() > 1) close(selected);
    else super.onBackPressed();
  }

  private void exitPlayer() {
    if (fullView == null) return;
    View v = fullView;
    fullView = null;
    viewport.removeView(v);
    var cb = fullCallback;
    fullCallback = null;
    cb.onCustomViewHidden();
    startStereo();
  }

  private void hideIme() {
    getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
  }

  private void toast(String msg) {
    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
  }

  private String window3DStatus() {
    if (!(onDevice || diagnostic)) return "Window 3D · Unavailable";
    if (unavailable) return "Window 3D · Retry";
    if (!enabled) return "Window 3D · Off";
    if (surfaceReady) return diagnostic ? "Window 3D · Preview" : "Window 3D · On";
    return fullView != null ? "Window 3D · Paused" : "Window 3D · Starting";
  }

  private void toggleStereo() {
    if (!(onDevice || diagnostic)) {
      toast("Window 3D requires Horizon OS SDK 207 or later");
      return;
    }
    if (unavailable) {
      unavailable = false;
      engine.close();
      engine = new DepthEngine(this);
      enabled = true;
    } else {
      enabled = !enabled;
    }
    prefs.edit().putBoolean("inline", enabled).apply();
    if (enabled) startStereo();
    else stopStereo();
    sync();
  }

  private void startStereo() {
    if (inline != null
        || !resumed
        || !enabled
        || unavailable
        || (!onDevice && !diagnostic)
        || selected == null
        || fullView != null) return;
    inline =
        new InlineStereo(
            this,
            viewport,
            selected.web,
            engine,
            script,
            diagnostic,
            () -> {
              surfaceReady = true;
              sync();
            },
            () -> {
              if (isDestroyed()) return;
              unavailable = true;
              stopStereo();
              sync();
              toast("Window 3D could not start. Select Window 3D to retry.");
            });
  }

  private void stopStereo() {
    surfaceReady = false;
    if (inline != null) {
      inline.close();
      inline = null;
    }
  }

  private void toggleBookmark() {
    String u = selected.url;
    if (bookmarks.containsKey(u)) {
      bookmarks.remove(u);
      toast("Bookmark removed");
    } else {
      bookmarks.put(u, selected.title);
      toast("Bookmark saved");
    }
    writeMap("bookmarks", bookmarks);
    sync();
  }

  private void menu() {
    PopupMenu p = new PopupMenu(this, more);
    String[] actions = {
      "New tab",
      "Home",
      "Forward",
      bookmarks.containsKey(selected.url) ? "Remove bookmark" : "Bookmark this page",
      "Bookmarks",
      "History",
      "Find in page",
      "Share page",
      "Inline media sample",
      window3DStatus()
    };
    for (int i = 0; i < actions.length; i++) p.getMenu().add(0, i, i, actions[i]);
    p.getMenu().getItem(2).setEnabled(selected.web.canGoForward());
    p.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 0 -> addTab(LocalPages.HOME);
            case 1 -> selected.web.loadUrl(LocalPages.HOME);
            case 2 -> selected.web.goForward();
            case 3 -> toggleBookmark();
            case 4 -> showList("Bookmarks", bookmarks);
            case 5 -> showList("History", history);
            case 6 -> {
              findBar.setVisibility(View.VISIBLE);
              findText.requestFocus();
              getSystemService(InputMethodManager.class)
                  .showSoftInput(findText, InputMethodManager.SHOW_IMPLICIT);
            }
            case 7 -> {
              Intent s =
                  new Intent(Intent.ACTION_SEND)
                      .setType("text/plain")
                      .putExtra(Intent.EXTRA_TEXT, selected.url);
              startActivity(Intent.createChooser(s, "Share page"));
            }
            case 8 -> selected.web.loadUrl(SAMPLE);
            case 9 -> toggleStereo();
          }
          return true;
        });
    p.show();
  }

  private String lastFind = "";

  private void find() {
    String t = findText.getText().toString();
    if (t.equals(lastFind) && !t.isEmpty()) selected.web.findNext(true);
    else {
      selected.web.findAllAsync(t);
      lastFind = t;
    }
  }

  private void closeFind() {
    if (findBar == null) return;
    findBar.setVisibility(View.GONE);
    if (selected != null) selected.web.clearMatches();
    lastFind = "";
  }

  private void showList(String title, LinkedHashMap<String, String> map) {
    var urls = new ArrayList<>(map.keySet());
    Collections.reverse(urls);
    var d = new AlertDialog.Builder(this).setTitle(title).setNegativeButton("Close", null);
    if (urls.isEmpty()) d.setMessage("No " + title.toLowerCase(Locale.ROOT) + " yet");
    else {
      String[] labels = urls.stream().map(u -> map.get(u) + "\n" + u).toArray(String[]::new);
      d.setItems(labels, (dialog, i) -> selected.web.loadUrl(urls.get(i)));
    }
    d.show();
  }

  private void readMap(String key, LinkedHashMap<String, String> map) {
    try {
      JSONArray list = new JSONArray(prefs.getString(key, "[]"));
      for (int i = 0; i < list.length(); i++) {
        var pair = list.getJSONArray(i);
        map.put(pair.getString(0), pair.getString(1));
      }
    } catch (JSONException ignored) {
    }
  }

  private void writeMap(String key, LinkedHashMap<String, String> map) {
    JSONArray a = new JSONArray();
    map.forEach((u, t) -> a.put(new JSONArray().put(u).put(t)));
    prefs.edit().putString(key, a.toString()).apply();
  }

  private void saveTabs() {
    if (selected == null || isFinishing()) return;
    JSONArray a = new JSONArray();
    for (Tab tab : tabs) a.put(tab.url);
    prefs.edit().putString("tabs", a.toString()).putInt("active", tabs.indexOf(selected)).apply();
  }

  private void restoreTabs() {
    try {
      var urls = new JSONArray(prefs.getString("tabs", "[]"));
      for (int i = 0; i < urls.length(); i++) {
        String u = urls.optString(i);
        if (isWeb(Uri.parse(u))) createTab(u).deferred = true;
      }
    } catch (JSONException ignored) {
    }
    if (tabs.isEmpty()) {
      addTab(LocalPages.HOME);
      return;
    }
    Tab t = tabs.get(Math.min(Math.max(0, prefs.getInt("active", 0)), tabs.size() - 1));
    select(t);
  }

  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code == 42 && files != null) {
      files.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
      files = null;
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    if (selected != null) selected.web.onResume();
    startStereo();
  }

  @Override
  protected void onPause() {
    resumed = false;
    stopStereo();
    if (selected != null) selected.web.onPause();
    saveTabs();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    stopStereo();
    if (files != null) files.onReceiveValue(null);
    for (Tab t : tabs) {
      viewport.removeView(t.web);
      t.web.destroy();
    }
    engine.close();
    super.onDestroy();
  }
}
