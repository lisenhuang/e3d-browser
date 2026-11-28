package app.stereoshift.quest;

import static android.opengl.GLES30.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.opengl.*;
import android.util.Log;
import android.view.SurfaceHolder;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Consumer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Transparent stereo surface in the page viewport. Input stays with the WebView underneath. */
final class PageLayer extends GLSurfaceView implements GLSurfaceView.Renderer {
  static final class Frame {
    final Bitmap pixels;
    final List<MediaRegion> regions;
    final Map<String, ByteBuffer> maps;
    final long generation;

    Frame(Bitmap pixels, List<MediaRegion> regions, Map<String, ByteBuffer> maps, long generation) {
      this.pixels = pixels;
      this.regions = regions;
      this.maps = maps;
      this.generation = generation;
    }
  }

  private final boolean diagnostic;
  private final Consumer<Bitmap> release;
  private final Runnable ready, failed;
  private Frame pending;
  private volatile long generation;
  private int program, color, depth, w, h, colorW, colorH;
  private int mappedRect, mappedEye, basePass, coverage, controlEdge, radii;
  private volatile boolean broken;

  PageLayer(
      Context context,
      boolean diagnostic,
      Consumer<Bitmap> release,
      Runnable ready,
      Runnable failed) {
    super(context);
    this.diagnostic = diagnostic;
    this.release = release;
    this.ready = ready;
    this.failed = failed;
    setZOrderOnTop(true);
    setEGLContextClientVersion(3);
    setEGLConfigChooser(8, 8, 8, 8, 0, 0);
    getHolder().setFormat(PixelFormat.TRANSLUCENT);
    setPreserveEGLContextOnPause(true);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    setFocusable(false);
    setClickable(false);
    setRenderer(this);
    setRenderMode(RENDERMODE_WHEN_DIRTY);
  }

  @Override
  public void surfaceCreated(SurfaceHolder h) {
    if (!diagnostic) {
      try {
        HorizonStereo.configure(this);
      } catch (LinkageError | RuntimeException e) {
        broken = true;
        post(failed);
      }
    }
    super.surfaceCreated(h);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldW, int oldH) {
    super.onSizeChanged(w, h, oldW, oldH);
    // Horizon OS sizes the stereo buffer. Only the non-Meta packed preview needs this.
    if (diagnostic && w > 0 && h > 0) {
      float scale = Math.min(1f, Math.min(2048f / w, 2048f / h));
      getHolder()
          .setFixedSize(2 * Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
    }
  }

  void postFailure() {
    post(failed);
  }

  synchronized void offer(Frame f) {
    if (pending != null) release.accept(pending.pixels);
    pending = f;
    requestRender();
  }

  synchronized void clear(long epoch) {
    generation = epoch;
    if (pending != null) {
      release.accept(pending.pixels);
      pending = null;
    }
    requestRender();
  }

  private synchronized Frame take() {
    Frame f = pending;
    pending = null;
    return f;
  }

  private static final String VERT =
      """
      #version 300 es
      uniform vec4 rect;
      out vec2 localUV;
      out vec2 pageUV;
      void main(){
          vec2 v=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
          localUV=v; pageUV=mix(rect.xy,rect.zw,v);
          gl_Position=vec4(pageUV.x*2.-1.,1.-2.*pageUV.y,0.,1.);
      }
      """;
  private static final String FRAG =
      """
#version 300 es
precision highp float;
precision highp int;
uniform sampler2D page;
uniform sampler2D depth;
uniform vec4 rect;
uniform int basePass,coverage;
uniform float eye,controlEdge;
uniform vec2 radii;
in vec2 localUV;
in vec2 pageUV;
out vec4 frag;
void main(){
    if(any(greaterThan(localUV,vec2(1.)))) discard;
    vec2 uv=localUV;
    if(basePass==0){
        ivec2 tile=min(ivec2(localUV*4.),ivec2(3));
        if((coverage & (1<<(tile.y*4+tile.x)))==0 || uv.y>1.-controlEdge) discard;
        vec2 edge=min(uv,1.-uv);
        if(all(lessThan(edge,radii)) && length(1.-edge/max(radii,vec2(.00001)))>1.) discard;
        float amplitude=min(.014, .008/max(.02,rect.z-rect.x));
        float shift=0.;
        for(int i=0;i<3;i++) shift=eye*amplitude*(texture(depth,clamp(uv+vec2(shift,0.),0.,1.)).r-.45);
        uv.x=clamp(uv.x+shift,0.,1.);
    }
    frag=vec4(texture(page,mix(rect.xy,rect.zw,uv)).rgb,1.);
}
""";

  private int compile(int type, String src) {
    int s = glCreateShader(type);
    glShaderSource(s, src);
    glCompileShader(s);
    int[] ok = {0};
    glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0);
    if (ok[0] == 0) throw new IllegalStateException(glGetShaderInfoLog(s));
    return s;
  }

  private static int texture() {
    int[] ids = {0};
    glGenTextures(1, ids, 0);
    glBindTexture(GL_TEXTURE_2D, ids[0]);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return ids[0];
  }

  @Override
  public void onSurfaceCreated(GL10 ignored, EGLConfig config) {
    try {
      int vs = compile(GL_VERTEX_SHADER, VERT), fs = compile(GL_FRAGMENT_SHADER, FRAG);
      program = glCreateProgram();
      glAttachShader(program, vs);
      glAttachShader(program, fs);
      glLinkProgram(program);
      int[] ok = {0};
      glGetProgramiv(program, GL_LINK_STATUS, ok, 0);
      if (ok[0] == 0) throw new IllegalStateException(glGetProgramInfoLog(program));
      glDeleteShader(vs);
      glDeleteShader(fs);
      glUseProgram(program);
      mappedRect = loc("rect");
      mappedEye = loc("eye");
      basePass = loc("basePass");
      coverage = loc("coverage");
      controlEdge = loc("controlEdge");
      radii = loc("radii");
      glUniform1i(loc("page"), 0);
      glUniform1i(loc("depth"), 1);
      color = texture();
      depth = texture();
      colorW = colorH = 0;
      glTexImage2D(
          GL_TEXTURE_2D,
          0,
          GL_R8,
          DepthEngine.WIDTH,
          DepthEngine.HEIGHT,
          0,
          GL_RED,
          GL_UNSIGNED_BYTE,
          null);
    } catch (RuntimeException e) {
      broken = true;
      Log.e("E3DBrowser", "Stereo renderer unavailable", e);
      post(failed);
    }
  }

  private int loc(String key) {
    return glGetUniformLocation(program, key);
  }

  @Override
  public void onSurfaceChanged(GL10 ignored, int width, int height) {
    // The callback can describe the logical holder. Address both eyes in the EGL drawable.
    var display = EGL14.eglGetCurrentDisplay();
    var surface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
    int[] size = new int[1];
    w =
        EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, size, 0) && size[0] > 0
            ? size[0]
            : width;
    h =
        EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, size, 0) && size[0] > 0
            ? size[0]
            : height;
    if (!broken && w >= 2 && h > 0) post(ready);
  }

  @Override
  public void onDrawFrame(GL10 ignored) {
    Frame f = take();
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    if (f == null) return;
    try {
      if (broken || f.generation != generation || w < 2 || h < 1) return;
      glUseProgram(program);
      glActiveTexture(GL_TEXTURE0);
      glBindTexture(GL_TEXTURE_2D, color);
      if (colorW != f.pixels.getWidth() || colorH != f.pixels.getHeight()) {
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, f.pixels, 0);
        colorW = f.pixels.getWidth();
        colorH = f.pixels.getHeight();
      } else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, f.pixels);
      glActiveTexture(GL_TEXTURE1);
      glBindTexture(GL_TEXTURE_2D, depth);
      if (diagnostic) {
        glUniform1i(basePass, 1);
        glUniform4f(mappedRect, 0, 0, 1, 1);
        drawEyes();
      }
      glUniform1i(basePass, 0);
      for (MediaRegion r : f.regions) {
        ByteBuffer map = f.maps.get(r.key);
        if (map == null) continue;
        glTexSubImage2D(
            GL_TEXTURE_2D,
            0,
            0,
            0,
            DepthEngine.WIDTH,
            DepthEngine.HEIGHT,
            GL_RED,
            GL_UNSIGNED_BYTE,
            map);
        glUniform4f(mappedRect, r.bounds.left, r.bounds.top, r.bounds.right, r.bounds.bottom);
        glUniform1i(coverage, r.mask);
        glUniform1f(controlEdge, r.controls);
        glUniform2f(radii, r.radiusX, r.radiusY);
        drawEyes();
      }
    } finally {
      release.accept(f.pixels);
    }
  }

  private void drawEyes() {
    int half = w / 2;
    for (int i = 0; i < 2; i++) {
      glViewport(i * half, 0, half, h);
      glUniform1f(mappedEye, i == 0 ? -1 : 1);
      glDrawArrays(GL_TRIANGLES, 0, 3);
    }
  }
}
