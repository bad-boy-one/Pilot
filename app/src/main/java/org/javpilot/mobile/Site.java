package org.javpilot.mobile;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

enum Site {
  JABLE("JableTV", "fs1.app", "/videos/[\\w.-]+/?", ".video-img-box"),
  MISSAV("MissAV", "missav.ai", "/(?:dm\\d*/)?(?:cn/)?[\\w.-]*\\d[\\w.-]*", ".thumbnail"),
  AV123("123AV", "123av.com", "/cn/v/[\\w-]+", ".card"),
  NETFLAV("Netflav", "netflav.com", "/video", ""),
  BADNEWS("bad.news", "bad.news", "/t/[1-9]\\d{0,15}", ".twi[data-tid]"),
  JAVDB("JavDB", "javdb.com", "/v/[\\w-]+", ".movie-list .item"),
  JAVBUS("JavBus", "www.javbus.com", "/[\\w.-]*\\d[\\w.-]*", "a.movie-box"),
  AVBASE("AVBase", "www.avbase.net", "/works/[a-z\\d_:-]+", ""),
  JAVMENU("JavMenu", "javmenu.com", "/zh/[A-Za-z0-9]{2,12}-\\d{2,6}[A-Za-z]?", ".card"),
  IPPONDO("一本道", "www.1pondo.tv"),
  MUSUME("天然むすめ", "www.10musume.com"),
  PACO("パコパコママ", "www.pacopacomama.com");
  final String label, host, cards;
  final Pattern detail;

  Site(String label, String host, String path, String cards) {
    this.label = label;
    this.host = host;
    this.detail = Pattern.compile(path, Pattern.CASE_INSENSITIVE);
    this.cards = cards;
  }

  Site(String label, String host) {
    this(label, host, "/movies/\\d{6}[_-]\\d{2,3}/", "");
  }

  boolean studioRanking() {
    return this == IPPONDO || this == MUSUME || this == PACO;
  }

  String root() {
    return "https://" + host;
  }

  boolean playable() {
    return this == JABLE || this == MISSAV || this == AV123 || this == BADNEWS;
  }

  boolean accepts(String url) {
    try {
      URI uri = URI.create(url);
      return "https".equals(uri.getScheme())
          && host.equalsIgnoreCase(uri.getRawAuthority())
          && (this == NETFLAV
              ? uri.getRawQuery() != null && uri.getRawQuery().matches("id=[a-zA-Z0-9_-]{1,64}")
              : uri.getRawQuery() == null)
          && uri.getRawFragment() == null
          && detail.matcher(uri.getRawPath()).matches();
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  String listUrl(String term, int page, String period) {
    if (page < 1 || page > 999 || term.length() > 120) throw new IllegalArgumentException("搜索条件无效");
    String q;
    try {
      q = URLEncoder.encode(term, StandardCharsets.UTF_8.name()).replace("+", "%20");
    } catch (java.io.UnsupportedEncodingException e) {
      throw new AssertionError(e);
    }
    if (!period.isEmpty()) {
      if (this == NETFLAV) {
        String url = root() + "/trending";
        // The bare page can be cached separately and overlap the explicit second page.
        if ("all".equals(period)) return url + "?page=" + page;
        if (!period.matches("month[1-6]")) throw new IllegalArgumentException("榜单周期无效");
        return url + "?range=month&value=" + period.substring("month".length()) + "&page=" + page;
      }
      if (studioRanking() && page == 1 && period.matches("weekly|monthly"))
        return root() + "/dyn/phpauto/movie_lists/list_" + period + "_0.json";
      if (this == JAVMENU && page == 1 && period.matches("daily|weekly|monthly")) {
        String path = period.equals("daily") ? "day" : period.equals("weekly") ? "week" : "month";
        return root() + "/zh/rank/censored/" + path;
      }
      if (this != JAVDB || !period.matches("daily|weekly|monthly"))
        throw new IllegalArgumentException("榜单无效");
      return root() + "/rankings/movies?p=" + period + "&t=censored&page=" + page;
    }
    String tail = page > 1 ? page + "/" : "";
    return root()
        + switch (this) {
          case JABLE -> (q.isEmpty() ? "/latest-updates/" : "/search/" + q + "/") + tail;
          case BADNEWS -> {
            if (!q.isEmpty()) throw new IllegalArgumentException("bad.news 仅提供热门作品");
            yield "/sort-hot" + (page == 1 ? "" : "/page-" + page);
          }
          case NETFLAV -> q.isEmpty() ? "/all?page=" + page
              : "/search?type=title&keyword=" + q + "&page=" + page;
          case MISSAV -> q.isEmpty()
              ? "/cn/new?sort=today_views" + (page == 1 ? "" : "&page=" + page)
              : "/cn/search/" + q + "?page=" + page;
          case AV123 ->
              (q.isEmpty() ? "/cn/recent?" : "/cn/search?keyword=" + q + "&sort=relevant&")
                  + "page="
                  + page;
          case JAVDB -> (q.isEmpty() ? "/?" : "/search?q=" + q + "&f=all&") + "page=" + page;
          case JAVBUS ->
              q.isEmpty()
                  ? (page == 1 ? "/" : "/page/" + page)
                  : "/search/" + q + (page == 1 ? "" : "/" + page) + "?type=&parent=";
          case AVBASE -> "/works?q=" + q + "&page=" + page;
          default -> throw new IllegalArgumentException("此来源仅提供排行榜");
        };
  }

  static Site byId(String id) {
    return valueOf(id.toUpperCase(Locale.ROOT));
  }
}
