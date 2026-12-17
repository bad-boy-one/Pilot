package org.javpilot.mobile;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.json.JSONObject;

final class RankingCache {
  interface Loader { JSONObject load() throws Exception; }

  static JSONObject get(File directory, Site site, String period, int page, LocalDate day,
                        Loader loader) throws Exception {
    site.listUrl("", page, period);
    long started = PageCacheStorage.generation;
    synchronized (site) {
      Path file = directory.toPath().resolve(site.name() + "-" + period + "-" + page + ".json");
      JSONObject old = null;
      try {
        JSONObject entry = new JSONObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        entry.getJSONObject("data").getJSONArray("items");
        old = entry;
      } catch (IOException | org.json.JSONException ignored) { }
      if (old != null && day.toString().equals(old.optString("day"))) return old.getJSONObject("data");
      JSONObject data;
      try {
        data = loader.load();
      } catch (Exception error) {
        if (old == null) throw error;
        return old.getJSONObject("data").put("cachedDay", old.getString("day"));
      }
      JSONObject entry = new JSONObject().put("day", day.toString()).put("data", data);
      try {
        PageCacheStorage.store(started, file, entry.toString().getBytes(StandardCharsets.UTF_8));
      } catch (IOException ignored) { /* A cache write must not discard fresh results. */ }
      return data;
    }
  }
}
