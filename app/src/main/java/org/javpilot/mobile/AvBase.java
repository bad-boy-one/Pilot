package org.javpilot.mobile;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Locale;
import org.json.*;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class AvBase {
  private static JSONObject props(Document doc, String path) throws Exception {
    Element script = doc.selectFirst("script#__NEXT_DATA__");
    if (script == null) throw new IOException("未能识别 AVBase 页面");
    JSONObject data = new JSONObject(script.data());
    JSONObject inline = data.optJSONObject("props");
    JSONObject props = inline == null ? null : inline.optJSONObject("pageProps");
    if (props != null && (props.has("works") || props.has("work"))) return props;
    String build = data.optString("buildId");
    if (!build.matches("[A-Za-z0-9_-]{1,100}")) throw new IOException("站点版本信息无效");
    Site site = Site.AVBASE;
    return new JSONObject(
            Network.fetch(site.root() + "/_next/data/" + build + "/" + path, site.host, ""))
        .getJSONObject("pageProps");
  }

  static JSONObject row(JSONObject work) throws JSONException {
    String code = work.optString("work_id"), prefix = work.optString("prefix", "");
    String id = prefix.isEmpty() || prefix.equals("null") ? code : prefix + ":" + code;
    String url = Site.AVBASE.root() + "/works/" + id;
    if (!Site.AVBASE.accepts(url)) return null;
    JSONArray products = work.optJSONArray("products");
    if (products == null) return null;
    JSONObject product = null;
    for (int i = 0; i < products.length(); i++) {
      JSONObject p = products.optJSONObject(i);
      if (p != null && !p.optString("title").isEmpty()) {
        product = p;
        break;
      }
    }
    if (product == null) return null;
    ArrayList<String> lines = new ArrayList<>();
    String date = product.optString("date", work.optString("min_date"));
    if (!date.isEmpty() && !date.equals("null")) lines.add("发行日期 " + date);
    JSONArray cast = work.optJSONArray("casts");
    ArrayList<String> names = new ArrayList<>();
    if (cast != null)
      for (int i = 0; i < cast.length(); i++) {
        JSONObject member = cast.optJSONObject(i);
        JSONObject actor = member == null ? null : member.optJSONObject("actor");
        if (actor != null && !actor.optString("name").isEmpty()) names.add(actor.optString("name"));
      }
    if (!names.isEmpty()) lines.add("演员 " + String.join("、", names));
    JSONObject info = product.optJSONObject("iteminfo");
    if (info != null && !info.optString("description").isEmpty())
      lines.add(info.optString("description"));
    String cover = product.optString("image_url", product.optString("thumbnail_url"));
    String title = work.optString("title");
    return new JSONObject()
        .put("source", "AVBASE")
        .put("url", url)
        .put("code", code.toUpperCase(Locale.ROOT))
        .put("title", title.isEmpty() || title.equals("null") ? product.optString("title") : title)
        .put("cover", cover.startsWith("https://") ? cover : "")
        .put("description", String.join("\n", lines));
  }

  static JSONObject listing(Document doc, String url, int page) throws Exception {
    URI uri = URI.create(url);
    JSONObject props = props(doc, "works.json?" + uri.getRawQuery());
    JSONArray works = props.getJSONArray("works"), items = new JSONArray();
    for (int i = 0; i < Math.min(works.length(), 100); i++) {
      JSONObject w = works.optJSONObject(i);
      if (w == null) continue;
      JSONObject item = row(w);
      if (item != null) items.put(item);
    }
    if (works.length() > 0 && items.length() == 0) throw new IOException("AVBase 作品数据格式已变化");
    boolean more =
        doc.selectFirst("a[rel=next], .pagination .next a") != null
            || props.optInt("totalPages", 0) > page
            || (works.length() > 0 && !props.has("totalPages"));
    return new JSONObject().put("items", items).put("more", more);
  }

  static JSONObject detail(Document doc, String url) throws Exception {
    String id = url.substring(url.lastIndexOf('/') + 1);
    JSONObject item = row(props(doc, "works/" + id + ".json?id=" + id).getJSONObject("work"));
    if (item == null || !item.getString("url").equals(url))
      throw new IOException("AVBase 详情与作品不匹配");
    return item;
  }
}
