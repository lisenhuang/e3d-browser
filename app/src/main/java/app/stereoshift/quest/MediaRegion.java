package app.stereoshift.quest;

import android.graphics.Rect;
import android.graphics.RectF;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;

/** Rectangles use top-left coordinates normalized to the WebView, excluding browser chrome. */
final class MediaRegion {
  final String key;
  final RectF bounds;
  final int mask;
  final boolean moving;
  final float controls, radiusX, radiusY;

  private MediaRegion(JSONArray row) throws JSONException {
    key = row.getString(0);
    bounds = new RectF(unit(row, 1), unit(row, 2), unit(row, 3), unit(row, 4));
    mask = row.getInt(5) & 65535;
    moving = row.getBoolean(6);
    controls = unit(row, 7);
    radiusX = unit(row, 8);
    radiusY = unit(row, 9);
  }

  private static float unit(JSONArray a, int i) throws JSONException {
    return Math.max(0, Math.min(1, (float) a.getDouble(i)));
  }

  Rect pixels(int w, int h) {
    return new Rect(
        Math.max(0, Math.round(bounds.left * w)),
        Math.max(0, Math.round(bounds.top * h)),
        Math.min(w, Math.round(bounds.right * w)),
        Math.min(h, Math.round(bounds.bottom * h)));
  }

  static List<MediaRegion> parse(String value) {
    var items = new ArrayList<MediaRegion>();
    try {
      JSONArray a = new JSONArray(value);
      for (int i = 0; i < Math.min(32, a.length()); i++) {
        var r = new MediaRegion(a.getJSONArray(i));
        if (!r.bounds.isEmpty() && r.mask != 0 && r.key.length() < 96) items.add(r);
      }
    } catch (JSONException ignored) {
      items.clear();
    }
    return items;
  }

  static boolean sameLayout(List<MediaRegion> a, List<MediaRegion> b) {
    if (a.size() != b.size()) return false;
    for (int i = 0; i < a.size(); i++) {
      var l = a.get(i);
      var r = b.get(i);
      if (!l.key.equals(r.key)
          || !l.bounds.equals(r.bounds)
          || l.mask != r.mask
          || l.moving != r.moving
          || l.controls != r.controls
          || l.radiusX != r.radiusX
          || l.radiusY != r.radiusY) return false;
    }
    return true;
  }
}
