package org.javpilot.mobile;

import java.io.IOException;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class Streams {
  private static final Pattern JABLE =
      Pattern.compile("\\bhlsUrl\\s*=\\s*['\"](https://[^'\"\\s]+)['\"]");
  private static final Pattern MISSAV =
      Pattern.compile("\\bsource\\s*=\\s*['\"](https://[^'\"\\s;]+\\.m3u8(?:\\?[^'\"\\s;]*)?)");
  private static final Pattern PACKED =
      Pattern.compile(
          "\\}\\('(.*?)',\\s*(\\d{1,2}),\\s*(\\d{1,5}),\\s*'([^']*)'\\.split\\('\\|'\\)",
          Pattern.DOTALL);
  private static final Pattern WORD = Pattern.compile("\\b[0-9a-z]+\\b");
  private static final Pattern PLAYER =
      Pattern.compile("^player\\(JSON\\.parse\\('((?:\\\\.|[^'\\\\])*)'\\)");
  private static final Pattern ESCAPE = Pattern.compile("\\\\(u[\\da-fA-F]{4}|x[\\da-fA-F]{2}|.)");

  record Source(String url, String referer) {}

  static String unpack(String script) {
    if (script.length() > 100_000) return "";
    Matcher packed = PACKED.matcher(script);
    if (!packed.find()) return script;
    int base = Integer.parseInt(packed.group(2)), count = Integer.parseInt(packed.group(3));
    if (base < 2 || base > 36) return "";
    String[] keys = packed.group(4).split("\\|", -1);
    Matcher tokens = WORD.matcher(packed.group(1));
    StringBuffer result = new StringBuffer();
    while (tokens.find()) {
      String value = tokens.group();
      try {
        int index = Integer.parseInt(value, base);
        if (index < count
            && index < keys.length
            && !keys[index].isEmpty()
            && Integer.toString(index, base).equals(value)) value = keys[index];
      } catch (NumberFormatException ignored) {
      }
      tokens.appendReplacement(result, Matcher.quoteReplacement(value));
      if (result.length() > 400_000) return "";
    }
    return tokens.appendTail(result).toString();
  }

  static String episodeToken(Document doc) throws Exception {
    Matcher player =
        PLAYER.matcher(Catalog.attr(doc.selectFirst(".watch__main[x-data]"), "x-data"));
    if (!player.find()) throw new IOException("未找到剧集信息");
    Matcher escapes = ESCAPE.matcher(player.group(1));
    StringBuffer json = new StringBuffer();
    while (escapes.find()) {
      String c = escapes.group(1);
      String value =
          c.length() > 1
              ? String.valueOf((char) Integer.parseInt(c.substring(1), 16))
              : switch (c) {
                case "n" -> "\n";
                case "r" -> "\r";
                case "t" -> "\t";
                default -> c;
              };
      escapes.appendReplacement(json, Matcher.quoteReplacement(value));
    }
    JSONArray episodes = new JSONArray(escapes.appendTail(json).toString());
    for (int i = 0; i < Math.min(100, episodes.length()); i++) {
      JSONObject item = episodes.optJSONObject(i);
      if (item == null) continue;
      Matcher url =
          Pattern.compile("^https://sadie-shop\\.site/e/([a-zA-Z0-9_]+)(?:\\?[^\\s#]*)?$")
              .matcher(item.optString("url"));
      if (url.matches()) return url.group(1);
    }
    throw new IOException("未找到可播放的剧集");
  }

  static boolean allowed(Site site, String host, String firstHost) {
    if (host == null) return false;
    return switch (site) {
      case JABLE ->
          host.equals("mushroomtrack.com") || host.endsWith(".mushroomtrack.com")
              || host.equals("alonestreaming.com") || host.endsWith(".alonestreaming.com");
      case MISSAV -> host.equals("surrit.com") || host.equals("c.surrit.com");
      case BADNEWS -> host.equals("video.twimg.com");
      case AV123 -> host.equals(firstHost);
      default -> false;
    };
  }

  static Source resolve(Site site, String url) throws Exception {
    if (!site.playable() || !site.accepts(url)) throw new IOException("此站点只提供资料");
    Document doc = Catalog.page(site, url);
    String media = "", referer = url;
    if (site == Site.BADNEWS) {
      media = BadNews.media(doc, url);
    } else if (site == Site.AV123) {
      String token = episodeToken(doc);
      referer = "https://sadie-shop.site/e/" + token;
      media =
          new JSONObject(
                  Network.fetch(
                      "https://sadie-shop.site/stream?id=" + token, "sadie-shop.site", referer))
              .getJSONObject("media")
              .getString("stream");
    } else {
      for (Element script : doc.select("script:not([src])")) {
        String data = script.data();
        if (site == Site.MISSAV && data.contains("eval(function")) data = unpack(data);
        Matcher m =
            (site == Site.MISSAV ? MISSAV : JABLE)
                .matcher(data.replace("\\/", "/").replace("\\'", "'"));
        if (m.find()) {
          media = m.group(1);
          break;
        }
      }
    }
    URI uri = URI.create(media);
    if (!"https".equals(uri.getScheme())
        || uri.getUserInfo() != null
        || (uri.getPort() != -1 && uri.getPort() != 443)
        || !allowed(site, uri.getHost(), uri.getHost())) throw new IOException("此作品暂无可用播放线路");
    return new Source(media, referer);
  }
}
