package app.stereoshift.quest;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.nio.*;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class DepthEngine {
  static final int WIDTH = 224, HEIGHT = 168;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Context context;
  private final Bitmap sample = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
  private final Canvas canvas = new Canvas(sample);
  private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Rect tile = new Rect(0, 0, WIDTH, HEIGHT);
  private final int[] pixels = new int[WIDTH * HEIGHT];
  private final FloatBuffer rgb = FloatBuffer.allocate(WIDTH * HEIGHT * 3);
  private OrtSession session;
  private boolean busy, closed, failed;

  DepthEngine(Context context) {
    this.context = context.getApplicationContext();
  }

  boolean ready() {
    return !closed && !failed && !busy;
  }

  void offer(Bitmap page, Rect crop, Consumer<ByteBuffer> receive) {
    if (!ready() || crop.isEmpty()) return;
    busy = true;
    canvas.drawBitmap(page, crop, tile, filter);
    sample.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
    worker.execute(
        () -> {
          ByteBuffer result = null;
          try {
            result = predict();
          } catch (Exception | LinkageError e) {
            Log.e("PaneBrowser", "Depth inference unavailable", e);
          }
          final ByteBuffer map = result;
          ui.post(
              () -> {
                busy = false;
                if (closed) return;
                if (map == null) failed = true;
                receive.accept(map);
              });
        });
  }

  private ByteBuffer predict() throws Exception {
    var env = OrtEnvironment.getEnvironment();
    if (session == null) {
      try (var in = context.getAssets().open("depth.onnx");
          var cfg = new OrtSession.SessionOptions()) {
        cfg.setIntraOpNumThreads(2);
        cfg.setInterOpNumThreads(1);
        session = env.createSession(LocalPages.readBytes(in), cfg);
      }
    }
    int n = pixels.length;
    for (int i = 0; i < n; i++) {
      int p = pixels[i];
      rgb.put(i, (((p >>> 16) & 255) / 255f - .485f) / .229f);
      rgb.put(n + i, (((p >>> 8) & 255) / 255f - .456f) / .224f);
      rgb.put(2 * n + i, ((p & 255) / 255f - .406f) / .225f);
    }
    try (var tensor = OnnxTensor.createTensor(env, rgb, new long[] {1, 3, HEIGHT, WIDTH});
        var result = session.run(Collections.singletonMap("pixel_values", tensor))) {
      var d = ((OnnxTensor) result.get(0)).getFloatBuffer();
      if (d.remaining() != n) throw new IllegalStateException("Unexpected depth dimensions");
      float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
      for (int i = 0; i < n; i++) {
        float v = d.get(i);
        lo = Math.min(lo, v);
        hi = Math.max(hi, v);
      }
      var map = ByteBuffer.allocateDirect(n);
      float scale = 255f / Math.max(1e-5f, hi - lo);
      for (int i = 0; i < n; i++) map.put(i, (byte) Math.round((d.get(i) - lo) * scale));
      return map;
    }
  }

  void close() {
    if (closed) return;
    closed = true;
    sample.recycle();
    worker.execute(
        () -> {
          if (session != null)
            try {
              session.close();
            } catch (OrtException ignored) {
            }
        });
    worker.shutdown();
  }
}
