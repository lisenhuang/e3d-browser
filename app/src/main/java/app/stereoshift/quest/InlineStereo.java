package app.stereoshift.quest;

import android.app.Activity;
import android.graphics.*;
import android.os.*;
import android.view.PixelCopy;
import android.view.View;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Captures the activity window's own color layer. The transparent stereo SurfaceView is a separate
 * layer.
 */
final class InlineStereo {
  private final Activity activity;
  private final FrameLayout viewport;
  private final WebView web;
  private final DepthEngine engine;
  private final String scan;
  private final PageLayer layer;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ArrayDeque<Bitmap> pool = new ArrayDeque<>();
  private final LinkedHashMap<String, ByteBuffer> maps = new LinkedHashMap<>(32, .75f, true);
  private final HashMap<String, Long> lastDepth = new HashMap<>();
  private List<MediaRegion> regions = List.of();
  private long epoch = 1, page = 1;
  private boolean closed, copying, probing, moving;
  private final View.OnLayoutChangeListener layout =
      (v, l, t, r, b, ol, ot, or, ob) -> {
        if (l != ol || t != ot || r != or || b != ob) scrolled();
      };

  InlineStereo(
      Activity activity,
      FrameLayout viewport,
      WebView web,
      DepthEngine engine,
      String scan,
      boolean diagnostic,
      Runnable ready,
      Runnable failed) {
    this.activity = activity;
    this.viewport = viewport;
    this.web = web;
    this.engine = engine;
    this.scan = scan;
    layer =
        new PageLayer(
            activity,
            diagnostic,
            this::release,
            () -> {
              if (!closed) ready.run();
            },
            () -> {
              if (!closed) failed.run();
            });
    layer.clear(epoch);
    viewport.addView(layer, new FrameLayout.LayoutParams(-1, -1));
    web.addOnLayoutChangeListener(layout);
    ui.post(probe);
  }

  void newDocument() {
    page++;
    maps.clear();
    lastDepth.clear();
    scrolled();
  }

  void scrolled() {
    if (closed) return;
    epoch++;
    regions = List.of();
    layer.clear(epoch);
    ui.removeCallbacks(capture);
    ui.removeCallbacks(probe);
    ui.postDelayed(probe, 55);
  }

  private final Runnable probe =
      new Runnable() {
        @Override
        public void run() {
          if (closed || probing || !web.isAttachedToWindow()) return;
          probing = true;
          long requested = epoch;
          web.evaluateJavascript(
              scan,
              value -> {
                probing = false;
                if (closed) return;
                if (requested == epoch) {
                  var next = MediaRegion.parse(value);
                  if (!MediaRegion.sameLayout(regions, next)) {
                    epoch++;
                    regions = next;
                    layer.clear(epoch);
                    moving = regions.stream().anyMatch(r -> r.moving);
                    ui.removeCallbacks(capture);
                    if (!next.isEmpty()) ui.post(capture);
                  }
                }
                ui.removeCallbacks(probe);
                ui.postDelayed(probe, requested == epoch ? 180 : 55);
              });
        }
      };
  private final Runnable capture =
      new Runnable() {
        @Override
        public void run() {
          if (closed || copying || regions.isEmpty()) return;
          int width = web.getWidth(), height = web.getHeight();
          if (width <= 0 || height <= 0 || !web.isShown()) {
            ui.postDelayed(this, 180);
            return;
          }
          float scale = Math.min(1f, Math.min(1600f / width, 1200f / height));
          Bitmap frame =
              acquire(
                  Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)));
          int[] pos = new int[2];
          web.getLocationInWindow(pos);
          Rect src = new Rect(pos[0], pos[1], pos[0] + width, pos[1] + height);
          long requested = epoch;
          copying = true;
          try {
            PixelCopy.request(
                activity.getWindow(),
                src,
                frame,
                code -> {
                  copying = false;
                  if (!closed
                      && code == PixelCopy.SUCCESS
                      && requested == epoch
                      && !regions.isEmpty()) {
                    var current = regions;
                    infer(frame, current);
                    var visible = new HashMap<String, ByteBuffer>();
                    for (var r : current) {
                      var d = maps.get(r.key);
                      if (d != null) visible.put(r.key, d);
                    }
                    layer.offer(new PageLayer.Frame(frame, current, visible, epoch));
                  } else release(frame);
                  if (!closed && !regions.isEmpty()) {
                    ui.removeCallbacks(this);
                    ui.postDelayed(this, moving ? 28 : 180);
                  }
                },
                ui);
          } catch (IllegalArgumentException e) {
            copying = false;
            release(frame);
            if (!closed) ui.postDelayed(this, 180);
          }
        }
      };

  private void infer(Bitmap frame, List<MediaRegion> current) {
    if (!engine.ready()) return;
    MediaRegion choice = null;
    long oldest = Long.MAX_VALUE, now = SystemClock.uptimeMillis();
    for (var r : current) {
      if (!maps.containsKey(r.key)) {
        choice = r;
        break;
      }
      long last = lastDepth.getOrDefault(r.key, 0L);
      if (r.moving && now - last >= 85 && last < oldest) {
        choice = r;
        oldest = last;
      }
    }
    if (choice == null) return;
    Rect crop = choice.pixels(frame.getWidth(), frame.getHeight());
    if (crop.isEmpty()) return;
    String key = choice.key;
    long document = page;
    lastDepth.put(key, now);
    engine.offer(
        frame,
        crop,
        depth -> {
          if (closed || page != document) return;
          if (depth == null) {
            layer.postFailure();
            return;
          }
          maps.put(key, depth);
          while (maps.size() > 64) {
            String first = maps.keySet().iterator().next();
            maps.remove(first);
            lastDepth.remove(first);
          }
          if (!copying && !regions.isEmpty()) {
            ui.removeCallbacks(capture);
            ui.post(capture);
          }
        });
  }

  private synchronized Bitmap acquire(int w, int h) {
    while (!pool.isEmpty()) {
      Bitmap b = pool.pop();
      if (b.getWidth() == w && b.getHeight() == h) return b;
      b.recycle();
    }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
  }

  private synchronized void release(Bitmap b) {
    if (closed || pool.size() >= 3) b.recycle();
    else pool.push(b);
  }

  void close() {
    closed = true;
    ui.removeCallbacksAndMessages(null);
    web.removeOnLayoutChangeListener(layout);
    layer.clear(++epoch);
    viewport.removeView(layer);
    maps.clear();
    lastDepth.clear();
    synchronized (this) {
      while (!pool.isEmpty()) pool.pop().recycle();
    }
  }
}
