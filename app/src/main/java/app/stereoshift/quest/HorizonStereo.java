package app.stereoshift.quest;

import android.view.SurfaceView;

/** These APIs are supplied by Horizon OS. The Maven artifact contains compile-time stubs. */
final class HorizonStereo {
  static boolean available() {
    try {
      return metavr.os.Build.Version.getApiVersion() >= 207;
    } catch (LinkageError | RuntimeException unavailable) {
      return false;
    }
  }

  static void configure(SurfaceView view) {
    metavr.view.SurfaceViewExt.setStereoComposition(
        view, metavr.view.SurfaceControlExt.STEREO_COMPOSITION_SIDE_BY_SIDE);
  }
}
