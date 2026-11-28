package app.stereoshift.quest;

import android.content.Context;
import android.util.Log;
import ai.onnxruntime.*;
import java.nio.*;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The render thread offers a new sample only when the previous one has finished. */
final class DepthEngine {
    static final int WIDTH = 224, HEIGHT = 168;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Consumer<String> status;
    private final Context context;
    private volatile boolean busy, closed, failed;
    private volatile ByteBuffer latest;
    private volatile int generation;
    private OrtSession session;
    private final ByteBuffer pixels = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4);
    private boolean announced;

    DepthEngine(Context context, Consumer<String> status) {
        this.context = context.getApplicationContext();
        this.status = status;
    }

    ByteBuffer input() { return closed || failed || busy ? null : pixels; }
    ByteBuffer output() { return latest; }
    synchronized void invalidate() { generation++; latest = null; }
    synchronized void submit() {
        if (closed || busy || failed) return;
        busy = true;
        final int requested = generation;
        worker.execute(() -> {
            try {
                OrtEnvironment env = OrtEnvironment.getEnvironment();
                if (session == null) {
                    try (var asset = context.getAssets().open("depth.onnx");
                         var config = new OrtSession.SessionOptions()) {
                        config.setIntraOpNumThreads(2);
                        config.setInterOpNumThreads(1);
                        session = env.createSession(readAll(asset), config);
                    }
                }
                int count = WIDTH * HEIGHT;
                FloatBuffer rgb = FloatBuffer.allocate(3 * count);
                float[] means = {.485f, .456f, .406f}, sd = {.229f, .224f, .225f};
                for (int i = 0; i < count; i++) {
                    for (int c = 0; c < 3; c++) {
                        float value = (pixels.get(i * 4 + c) & 255) / 255f;
                        rgb.put(c * count + i, (value - means[c]) / sd[c]);
                    }
                }
                try (var tensor = OnnxTensor.createTensor(env, rgb, new long[]{1,3,HEIGHT,WIDTH});
                     var result = session.run(Collections.singletonMap("pixel_values", tensor))) {
                    var depth = ((OnnxTensor) result.get(0)).getFloatBuffer();
                    if (depth.remaining() != count) throw new IllegalStateException("Depth size mismatch");
                    float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
                    for (int i = 0; i < count; i++) {
                        low = Math.min(low, depth.get(i));
                        high = Math.max(high, depth.get(i));
                    }
                    var map = ByteBuffer.allocateDirect(count);
                    float scale = 255f / Math.max(high - low, 1e-5f);
                    for (int i = 0; i < count; i++) map.put(i, (byte)Math.round((depth.get(i) - low) * scale));
                    synchronized (this) {
                        if (requested == generation && !closed) latest = map;
                    }
                    if (!announced) { announced = true; status.accept("Depth ready"); }
                }
            } catch (Exception | LinkageError e) {
                failed = true;
                status.accept("Depth unavailable");
                Log.e("StereoShift", "Depth inference failed", e);
            } finally { busy = false; }
        });
    }
    static byte[] readAll(java.io.InputStream input) throws java.io.IOException {
        var out = new java.io.ByteArrayOutputStream();
        byte[] block = new byte[16384]; int size;
        while ((size = input.read(block)) != -1) out.write(block, 0, size);
        return out.toByteArray();
    }
    synchronized void close() {
        closed = true;
        worker.execute(() -> { if (session != null) try { session.close(); } catch (OrtException ignored) {} });
        worker.shutdown();
    }
}
