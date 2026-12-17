package org.javpilot.mobile;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class BadNews {
  private static final Site SITE = Site.BADNEWS;

  private static JSONObject row(Element card, Element video, String url) throws JSONException {
    String author = Catalog.text(card.selectFirst(".info2 a .time"));
    String duration = Catalog.text(card.selectFirst(".ct-time"));
    String title = Catalog.text(card.selectFirst("h3 a.nm"));
    if (title.isEmpty() || title.equalsIgnoreCase("Watch video"))
      title = author.isEmpty() ? "bad.news #" + video.attr("data-id") : author;
    String cover = video.absUrl("poster");
    return new JSONObject().put("source", SITE.name()).put("url", url)
        .put("title", title).put("code", Catalog.code(title))
        .put("cover", cover.startsWith("https://") ? cover : "")
        .put("description", (author + "  " + duration).trim());
  }

  private static JSONArray cards(Document doc, String exclude) throws JSONException {
    JSONArray result = new JSONArray();
    Set<String> seen = new HashSet<>();
    seen.add(exclude);
    for (Element card : doc.select(SITE.cards)) {
      // Related video captions link to the author. The topic ID identifies the work.
      String id = card.attr("data-tid");
      String url = SITE.root() + "/t/" + id;
      if (!SITE.accepts(url)) continue;
      Element video = card.selectFirst("video[data-id=" + id + "]");
      if (video == null || !seen.add(url)) continue;
      result.put(row(card, video, url));
      if (result.length() == 60) break;
    }
    return result;
  }

  static JSONObject listing(Document doc, int page) throws IOException, JSONException {
    JSONArray items = cards(doc, "");
    String current = Catalog.text(doc.selectFirst(".pagination a.active"));
    if (items.length() == 0 || (!current.isEmpty() && !current.equals(String.valueOf(page))))
      throw new IOException("未能读取 bad.news 热门作品，请重试");
    Element next = doc.selectFirst(".pagination a.next-page[href]");
    boolean more = next != null && page < 999 && SITE.listUrl("", page + 1, "").equals(next.absUrl("href"));
    return new JSONObject().put("items", items).put("more", more);
  }

  private static Element mainVideo(Document doc, String url) throws IOException {
    // The page also embeds complete players for other topics.
    String id = url.substring(url.lastIndexOf('/') + 1);
    Element video = doc.selectFirst(".twi .expando video[data-id=" + id + "]");
    if (video == null) throw new IOException("未能识别 bad.news 作品详情");
    return video;
  }

  static JSONObject detail(Document doc, String url) throws IOException, JSONException {
    Element video = mainVideo(doc, url);
    return row(video.closest(".twi"), video, url).put("related", cards(doc, url));
  }

  static String media(Document doc, String url) throws IOException {
    HttpUrl media = HttpUrl.parse(mainVideo(doc, url).attr("data-source"));
    if (media == null || !media.isHttps() || media.port() != 443
        || !media.username().isEmpty() || !media.password().isEmpty()
        || !Streams.allowed(SITE, media.host(), null)
        || !(media.encodedPath().endsWith(".m3u8") || media.encodedPath().endsWith(".mp4")))
      throw new IOException("此作品暂无可用播放线路");
    return media.toString();
  }
}
