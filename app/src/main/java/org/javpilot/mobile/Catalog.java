package org.javpilot.mobile;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class Catalog {
  static final Pattern CODE =
      Pattern.compile("(?i)(?:FC2[-_ ]*(?:PPV[-_ ]*)?\\d{4,9}|[A-Z]{2,12}[-_]\\d{2,8})(?!\\d)");

  static String text(Element node) {
    return node == null ? "" : node.text().trim();
  }

  static String attr(Element node, String key) {
    return node == null ? "" : node.attr(key).trim();
  }

  static String code(String input) {
    Matcher match = CODE.matcher(input);
    return match.find() ? match.group().toUpperCase(Locale.ROOT).replace('_', '-') : "";
  }

  static String picture(Element node) {
    if (node != null)
      for (String key :
          new String[] {
            "data-original", "data-src", "data-lazy-src", "src", "content", "data-preview", "href"
          }) {
        String url = node.absUrl(key);
        if (url.startsWith("https://")) return url;
      }
    return "";
  }

  static JSONArray cards(Site site, Document doc) throws JSONException {
    return cards(site, doc.select(site.cards));
  }

  private static JSONArray cards(Site site, Iterable<Element> cards) throws JSONException {
    JSONArray items = new JSONArray();
    Set<String> seen = new HashSet<>();
    for (Element card : cards) {
      Element anchor = card.is("a[href]") ? card : card.selectFirst(site == Site.JAVMENU ? ".card-body a[href]" : "a[href]");
      if (anchor == null) continue;
      String url = anchor.absUrl("href");
      if (!site.accepts(url) || !seen.add(url)) continue;
      Element img = card.selectFirst("img");
      String title =
          text(
              card.selectFirst(
                  ".video-title, .detail a, h3 a, a.text-secondary, .card__title, .vside__title, .photo-info"
                      + " span"));
      if (title.isEmpty()) title = attr(anchor, "title");
      if (site == Site.JAVMENU) {
        Element caption = card.selectFirst(".card-text");
        title = attr(caption, "title");
        if (title.isEmpty()) title = text(caption);
      }
      if (title.isEmpty()) title = attr(img, "alt");
      String id = code(url + " " + title + " " + card.text());
      if (title.isEmpty()) title = id.isEmpty() ? text(anchor) : id;
      String cover = picture(img != null ? img : card.selectFirst("[data-preview]"));
      if (site == Site.AV123 && cover.isEmpty()) {
        String slug = url.substring(url.lastIndexOf('/') + 1);
        if (slug.length() <= 160) cover = Av123Artwork.url(slug, false);
      }
      items.put(
          new JSONObject()
              .put("source", site.name())
              .put("url", url)
              .put("title", title)
              .put("code", id)
              .put("cover", cover));
      if (items.length() == 60) break;
    }
    return items;
  }

  // MissAV can put the poster and caption in separate links outside .thumbnail.
  static JSONArray missAvCards(Document doc) throws JSONException {
    Map<String, JSONObject> items = new LinkedHashMap<>();
    for (Element link : doc.select("a[href]")) {
      String url = link.absUrl("href").replaceFirst("[?#].*$", "").replaceFirst("/$", "");
      if (!Site.MISSAV.accepts(url)) continue;
      String slug = url.substring(url.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
      Element poster = link.selectFirst("img, video[poster]");
      Element card = link.closest(Site.MISSAV.cards);
      if (poster == null && card == null && code(slug).isEmpty()) continue;
      if (poster == null && card != null) poster = card.selectFirst("img, video[poster]");
      String cover = picture(poster);
      if (poster != null && poster.is("video")) {
        String image = poster.absUrl("poster");
        cover = image.startsWith("https://") ? image : "";
      }
      String title = attr(link, "title");
      if (title.isEmpty()) title = attr(poster, "alt");
      if (title.isEmpty() && link.selectFirst("img, video") == null) title = text(link);
      String id = code(slug + " " + title);
      JSONObject row = items.get(slug);
      if (row == null) {
        if (items.size() >= 60 || (id.isEmpty() && card == null)) continue;
        row = new JSONObject().put("source", Site.MISSAV.name()).put("url", url)
            .put("code", id).put("title", id).put("cover", "");
        items.put(slug, row);
      }
      if (!cover.isEmpty() && row.getString("cover").isEmpty()) row.put("cover", cover);
      if (!title.isEmpty() && (row.getString("title").equals(id) || link.hasClass("text-secondary")))
        row.put("title", title);
    }
    return new JSONArray(items.values());
  }

  // Playback needs the scripts from the same work page that supplied the details.
  private record WorkPage(String html, long fetchedAt) {}
  private static final Map<String, WorkPage> recentMissAvPages = new LinkedHashMap<>();

  static void clearRecentPages() {
    synchronized (recentMissAvPages) { recentMissAvPages.clear(); }
  }

  static int recentPageCount() {
    synchronized (recentMissAvPages) { return recentMissAvPages.size(); }
  }

  static Document page(Site site, String url) throws IOException {
    long started = PageCacheStorage.generation;
    boolean reuse = site == Site.MISSAV && site.accepts(url);
    if (reuse) {
      WorkPage cached;
      synchronized (recentMissAvPages) {
        cached = recentMissAvPages.get(url);
      }
      if (cached != null && System.nanoTime() - cached.fetchedAt() < 60_000_000_000L)
        return Jsoup.parse(cached.html(), url);
    }
    String html = Network.fetch(url, site.host, "");
    Document doc = Jsoup.parse(html, url);
    if (doc.selectFirst("#challenge-form, #challenge-running") != null
        || doc.title().toLowerCase(Locale.ROOT).contains("just a moment"))
      throw new IOException("站点暂时无法访问");
    if (reuse && html.length() <= 512 * 1024) {
      synchronized (recentMissAvPages) {
        if (started != PageCacheStorage.generation) return doc;
        recentMissAvPages.put(url, new WorkPage(html, System.nanoTime()));
        if (recentMissAvPages.size() > 4)
          recentMissAvPages.remove(recentMissAvPages.keySet().iterator().next());
      }
    }
    return doc;
  }

  static JSONObject listing(Site site, String term, int page, String period) throws Exception {
    String url = site.listUrl(term, page, period);
    if (site.studioRanking())
      return studioList(site, new JSONObject(Network.fetch(url, site.host, "")));
    Document doc = page(site, url);
    if (site == Site.AVBASE) return AvBase.listing(doc, url, page);
    if (site == Site.NETFLAV && !period.isEmpty()) return Netflav.trending(doc, page);
    return parseListing(site, doc, page);
  }

  static JSONObject parseListing(Site site, Document doc, int page) throws Exception {
    if (site == Site.BADNEWS) return BadNews.listing(doc, page);
    if (site == Site.NETFLAV) return Netflav.listing(doc, page);
    JSONArray items = cards(site, doc);
    boolean more =
        doc.selectFirst(
                "a[rel=next], link[rel=next], a.pagination-next[href], .pagination a.next, .pagination .next a,"
                    + " a[aria-label=Next], #next[href]")
            != null;
    for (Element a : doc.select(".pagination a[href]")) {
      if (a.text().matches("[0-9]{1,3}") && Integer.parseInt(a.text()) > page) more = true;
    }
    if (items.length() == 0
        && !doc.text().matches("(?is).*(no results|nothing found|暂无|暫無|没有找到|沒有找到|找不到|沒有結果|无结果).*")
        && doc.selectFirst(".no-results,.no-result,.search-no-results,h5.inactive-color") == null)
      throw new IOException("未能识别站点列表，可重试或切换来源");
    return new JSONObject().put("items", items).put("more", site != Site.JAVMENU && more);
  }

  static JSONObject studioList(Site site, JSONObject data) throws JSONException, IOException {
    JSONArray rows = data.getJSONArray("Rows"), items = new JSONArray();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < rows.length() && items.length() < 60; i++) {
      JSONObject row = rows.optJSONObject(i);
      if (row == null) continue;
      String id = row.optString("MovieID");
      String url = site.root() + "/movies/" + id + "/";
      if (!site.accepts(url) || !seen.add(id)) continue;
      String cover = row.optString("ThumbHigh", row.optString("MovieThumb"));
      String desc = String.join("\n", row.optString("Actor"), row.optString("Release"), row.optString("Desc")).trim();
      items.put(new JSONObject().put("source", site.name()).put("url", url).put("title", row.optString("Title", id))
          .put("code", id).put("cover", cover.startsWith("https://") ? cover : "").put("description", desc));
    }
    if (items.length() == 0) throw new IOException("暂时无法读取此来源的排行榜");
    return new JSONObject().put("items", items).put("more", false);
  }

  static JSONArray relatedCards(Site site, Document doc) throws JSONException {
    if (site == Site.MISSAV) return missAvCards(doc);
    if (site == Site.AV123) {
      JSONArray related = cards(site, doc.select(".watch-side a.vside[href]"));
      if (related.length() > 0) return related;
    }
    return cards(site, doc);
  }

  static JSONObject detail(Site site, String url) throws Exception {
    if (!site.accepts(url)) throw new IOException("作品地址无效");
    Document doc = page(site, url);
    if (site == Site.AVBASE) return AvBase.detail(doc, url);
    if (site == Site.BADNEWS) return BadNews.detail(doc, url);
    if (site == Site.NETFLAV) return Netflav.detail(doc, url);
    String title = attr(doc.selectFirst("meta[property=og:title]"), "content");
    if (title.isEmpty())
      title =
          text(doc.selectFirst(".video-info h4, .archive-title h1, h1, h2.title, .container h3"));
    if (title.isEmpty()) throw new IOException("未能识别作品详情");
    String desc =
        text(
            doc.selectFirst(
                ".video-info .desc, .watch__desc-text, .video-description, .movie-panel-info,"
                    + " .movie .info"));
    if (desc.isEmpty()) desc = attr(doc.selectFirst("meta[name=description]"), "content");
    Element image =
        doc.selectFirst("meta[property=og:image], a.bigImage, .video-cover img, .video-info img");
    JSONObject work = new JSONObject()
        .put("source", site.name())
        .put("url", url)
        .put("title", title)
        .put("code", code(url + " " + title))
        .put("cover", picture(image))
        .put("description", desc)
        .put("actresses", Actresses.cast(site, doc))
        .put("related", relatedCards(site, doc));
    if (site == Site.AV123) work.put("uncensored", av123Uncensored(doc));
    return work;
  }

  // Navigation contains the same category links on every page.
  static Boolean av123Uncensored(Document doc) {
    for (Element link : doc.select(".watch__info-row dd a[href]")) {
      switch (link.absUrl("href")) {
        case "https://123av.com/cn/uncensored", "https://123av.com/cn/uncensored-leaked":
          return true;
        case "https://123av.com/cn/censored":
          return false;
      }
    }
    return null;
  }
}
