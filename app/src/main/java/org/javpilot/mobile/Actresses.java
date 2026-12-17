package org.javpilot.mobile;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class Actresses {
  private static final Pattern BACKGROUND =
      Pattern.compile("url\\(\\s*['\"]?(https://[^'\"\\s)]+)");

  // The canonical profile URL is also the favorite ID, independent of page or tracking parameters.
  static String profile(Site site, String link) {
    HttpUrl url = HttpUrl.parse(link);
    if (url == null || !url.isHttps() || !url.host().equals(site.host) || url.port() != 443
        || !url.username().isEmpty() || !url.password().isEmpty()) return "";
    String path = url.encodedPath().replaceFirst("/$", "");
    if (site == Site.NETFLAV) {
      String name = url.queryParameter("actress");
      if (!path.equals("/all") || url.querySize() != 1 || name == null
          || name.trim().isEmpty() || name.length() > 120) return "";
      return url.newBuilder().encodedPath("/all").query(null)
          .addQueryParameter("actress", name).fragment(null).build().toString();
    }
    if (site == Site.MISSAV)
      path = path.replaceFirst("^/(?:dm\\d*/)?(?:cn/)?actresses/", "/cn/actresses/");
    String prefix = site == Site.JABLE ? "/models/" : "/cn/actresses/";
    if ((site != Site.JABLE && site != Site.AV123 && site != Site.MISSAV) || !path.startsWith(prefix))
      return "";
    String slug = path.substring(prefix.length());
    if (!slug.matches("[a-zA-Z0-9._~%+()-]{1,512}") || slug.matches("(?i).*(%2f|%5c).*")) return "";
    return site.root() + path + (site == Site.JABLE ? "/" : "");
  }

  static String pageUrl(Site site, String url, int page) {
    if (url.isEmpty() || !url.equals(profile(site, url)) || page < 1 || page > 999)
      throw new IllegalArgumentException("女优主页地址或页码无效");
    if (page == 1) return url;
    if (site == Site.NETFLAV) return url + "&page=" + page;
    return url + (site == Site.JABLE ? page + "/" : "?page=" + page);
  }

  static JSONArray cast(Site site, Document doc) throws JSONException {
    String selector = switch (site) {
      case JABLE -> ".models a[href], a.model[href]";
      case AV123 -> ".watch__info-row a[href*=/actresses/]";
      case MISSAV -> "a[href*=/actresses/]";
      case NETFLAV -> "a[href*='/all?actress=']";
      default -> "";
    };
    JSONArray people = new JSONArray();
    if (selector.isEmpty()) return people;
    Set<String> seen = new HashSet<>();
    for (Element link : doc.select(selector)) {
      if (link.closest("nav, footer, header, aside, .thumbnail, .video-img-box") != null) continue;
      String url = profile(site, link.absUrl("href"));
      if (url.isEmpty() || seen.contains(url)) continue;
      Element image = link.selectFirst("img");
      String name = Catalog.attr(link.selectFirst("[title]"), "title");
      if (name.isEmpty()) name = Catalog.attr(link, "title");
      if (name.isEmpty()) name = Catalog.text(link);
      if (name.isEmpty()) name = Catalog.attr(image, "alt");
      if (name.isEmpty()) continue;
      seen.add(url);
      people.put(new JSONObject().put("kind", "actress").put("source", site.name())
          .put("url", url).put("title", name).put("cover", Catalog.picture(image)));
    }
    return people;
  }

  static String avatar(Site site, Document doc) {
    if (site == Site.AV123) {
      Matcher match = BACKGROUND.matcher(Catalog.attr(doc.selectFirst(".ahero__avatar"), "style"));
      if (match.find()) return match.group(1);
    }
    return Catalog.picture(doc.selectFirst(
        "img.avatar[src*=/models/], .ahero__avatar img, img[src*=/actresses/], img[data-src*=/actresses/]"));
  }
}
