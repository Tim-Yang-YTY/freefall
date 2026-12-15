package dev.freefall.android;

import android.content.*;
import org.json.*;

final class Store {
  static android.content.SharedPreferences p(Context c) {
    return c.getSharedPreferences("freefall", 0);
  }

  static String url(Context c) {
    return p(c).getString("url", "ws://127.0.0.1:8765/v1/session");
  }

  static synchronized JSONArray history(Context c) {
    try {
      return new JSONArray(p(c).getString("history", "[]"));
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  static synchronized void record(Context c, String kind, String text) {
    try {
      JSONArray old = history(c), n = new JSONArray();
      n.put(
          new JSONObject()
              .put("kind", kind)
              .put("text", text)
              .put("time", System.currentTimeMillis()));
      for (int i = 0; i < Math.min(199, old.length()); i++) n.put(old.get(i));
      p(c).edit().putString("history", n.toString()).apply();
    } catch (Exception ignored) {
    }
  }
}
