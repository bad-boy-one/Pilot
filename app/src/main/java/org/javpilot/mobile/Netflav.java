package org.javpilot.mobile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class Netflav {
  private static final Site SITE = Site.NETFLAV;

  // Read only the server-rendered catalogue state. The surrounding page also
  // contains duplicate mobile links, advertisements and player configuration.
  private static JSONObject state(Document doc) throws IOException {
    Element script = doc.selectFirst("script#__NEXT_DATA__");
    if (script == null) throw new IOException("未能识别 Netflav 页面");
    try {
      return new JSONObject(script.data()).getJSONObject("props").getJSONObject("initialState");
    } catch (JSONException invalid) {
      throw new IOException("未能读取 Netflav 页面数据");
    }
  }

  private static String text(JSONObject data, String key) {
    Object value = data.opt(key);
    return value instanceof String ? ((String) value).trim() : "";
  }

  private static String cover(JSONObject data) {
    for (String key : new String[]{"preview", "preview_hp"}) {
      String image = text(data, key);
      if (!image.startsWith("https://")) continue;
      HttpUrl url = HttpUrl.parse(image);
      if (url != null && url.isHttps() && url.port() == 443
          && url.username().isEmpty() && url.password().isEmpty()) return url.toString();
    }
    return "";
  }

  private static JSONObject row(JSONObject data) throws JSONException {
    if (data == null || data.optBoolean("isDeleted")) return null;
    String url = SITE.root() + "/video?id=" + text(data, "videoId");
    if (!SITE.accepts(url)) return null;
    String title = text(data, "title_zh");
    if (title.isEmpty()) title = text(data, "title");
    if (title.isEmpty()) title = text(data, "title_en");
    String code = text(data, "code").toUpperCase(Locale.ROOT).replaceFirst("^FC2-PPV +", "FC2-PPV-");
    if (code.isEmpty()) code = Catalog.code(title);
    if (title.isEmpty() && code.isEmpty()) return null;
    String image = cover(data);
    // Some trending cards contain a placeholder and keep the poster in the original video.
    JSONObject video = data.optJSONObject("video");
    if (image.isEmpty() && video != null && text(data, "videoId").equals(text(video, "videoId")))
      image = cover(video);
    return new JSONObject().put("source", SITE.name()).put("url", url)
        .put("title", title.isEmpty() ? code : title).put("code", code).put("cover", image);
  }

  private static JSONArray rows(String exclude, JSONArray... groups) throws JSONException {
    JSONArray result = new JSONArray();
    Set<String> seen = new HashSet<>();
    seen.add(exclude);
    for (JSONArray group : groups) {
      if (group == null) continue;
      for (int i = 0; i < group.length() && result.length() < 60; i++) {
        JSONObject item = row(group.optJSONObject(i));
        if (item != null && seen.add(item.getString("url"))) result.put(item);
      }
    }
    return result;
  }

  static JSONObject listing(Document doc, int page) throws IOException, JSONException {
    JSONObject state = state(doc);
    JSONObject list = state.optJSONObject("search");
    if (list == null || !list.has("docs")) list = state.optJSONObject("all");
    return parsePage(list, page);
  }

  static JSONObject trending(Document doc, int page) throws IOException, JSONException {
    // Never cache a regular catalogue response as a ranking if the site redirects.
    return parsePage(state(doc).optJSONObject("trending"), page);
  }

  private static JSONObject parsePage(JSONObject list, int page) throws IOException, JSONException {
    JSONArray docs = list == null ? null : list.optJSONArray("docs");
    if (docs == null || list.optBoolean("isError") || list.optInt("page", page) != page)
      throw new IOException("未能读取 Netflav 作品列表，请重试");
    JSONArray items = rows("", docs);
    if (docs.length() > 0 && items.length() == 0)
      throw new IOException("Netflav 作品数据格式已变化");
    return new JSONObject().put("items", items)
        .put("more", items.length() > 0 && list.optInt("pages") > page);
  }

  static JSONObject detail(Document doc, String url) throws IOException, JSONException {
    JSONObject video = state(doc).optJSONObject("video");
    JSONObject data = video == null ? null : video.optJSONObject("data");
    JSONObject item = row(data);
    if (item == null || !url.equals(item.getString("url")))
      throw new IOException("未能读取对应的 Netflav 作品详情，请重试");
    ArrayList<String> lines = new ArrayList<>();
    String date = text(data, "videoDate");
    if (date.matches("\\d{4}-\\d{2}-\\d{2}.*")) lines.add("发行日期 " + date.substring(0, 10));
    String producer = text(data, "producer");
    if (!producer.isEmpty()) lines.add("制作商 " + producer);
    String description = text(data, "description");
    if (!description.isEmpty() && !description.equals(item.getString("title"))) lines.add(description);
    return item.put("description", String.join("\n", lines))
        .put("actresses", Actresses.cast(SITE, doc))
        .put("related", rows(url, data.optJSONArray("related1"), data.optJSONArray("related2")));
  }
}
