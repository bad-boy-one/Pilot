package org.javpilot.mobile;

import static org.junit.Assert.*;

import java.io.IOException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

public class BadNewsTest {
  private static final Site SITE = Site.BADNEWS;
  private static final String URL = "https://bad.news/t/123";
  private static final String MEDIA = "https://video.twimg.com/example/pl/index.m3u8?tag=14";
  private static final String VIDEO = "<video data-id='123' poster='/cover.jpg' data-source='" + MEDIA + "'></video>";
  private static final String CARD = "<div class='twi' data-tid='123'>"
      + "<div class='info2'><a href='/search/user'><img src='/avatar'><span class='time'>作者</span></a></div>"
      + "<h3><a class='nm' href='/t/123'>TEST-123<br>标题</a><a href='/tag/other'>其他</a></h3>"
      + VIDEO + "<div class='ct-time'>00:01:20</div></div>";
  private static final String MAIN = "<div class='twi'><div class='cnt' data-tid='123'>"
      + "<h3><a class='nm' href='/search/user'>示例</a></h3></div>"
      + "<div class='expando'>" + VIDEO + "</div></div>";

  @Test public void onlyHotPagesAndNumericTopics() {
    assertEquals("https://bad.news/sort-hot", SITE.listUrl("", 1, ""));
    assertEquals("https://bad.news/sort-hot/page-2", SITE.listUrl("", 2, ""));
    assertThrows(IllegalArgumentException.class, () -> SITE.listUrl("query", 1, ""));
    assertThrows(IllegalArgumentException.class, () -> SITE.listUrl("", 1, "daily"));
    assertTrue(SITE.accepts(URL));
    assertFalse(SITE.accepts(URL + "?ref=123"));
    assertFalse(SITE.accepts("https://bad.news.example/t/123"));
    assertFalse(SITE.accepts("https://bad.news/t/other"));
  }

  @Test public void hotFeedUsesPostersAndChecksPagination() throws Exception {
    String html = CARD + CARD + CARD.replace("data-tid='123'", "data-tid='456'")
        + "<div class='pagination'><a class='active'>1</a>"
        + "<a class='next-page' href='/sort-hot/page-2'>下一页</a></div>";
    Document doc = Jsoup.parse(html, SITE.root());
    JSONObject list = Catalog.parseListing(SITE, doc, 1);
    assertTrue(list.getBoolean("more"));
    assertEquals(1, list.getJSONArray("items").length());
    JSONObject row = list.getJSONArray("items").getJSONObject(0);
    assertEquals(URL, row.getString("url"));
    assertEquals("TEST-123 标题", row.getString("title"));
    assertEquals("TEST-123", row.getString("code"));
    assertEquals("https://bad.news/cover.jpg", row.getString("cover"));
    assertEquals("作者  00:01:20", row.getString("description"));
    assertThrows(IOException.class, () -> BadNews.listing(doc, 2));
    doc.select(".next-page").attr("href", "/sort-new/page-2");
    assertFalse(BadNews.listing(doc, 1).getBoolean("more"));
    doc.select(".next-page").remove();
    assertFalse(BadNews.listing(doc, 1).getBoolean("more"));
    assertThrows(IOException.class, () -> BadNews.listing(Jsoup.parse("<html></html>"), 1));
  }

  @Test public void playerMustBelongToTheRequestedTopic() throws Exception {
    Document doc = Jsoup.parse(MAIN + CARD + CARD.replace("123", "456"), URL);
    JSONObject detail = BadNews.detail(doc, URL);
    assertEquals("示例", detail.getString("title"));
    assertEquals(1, detail.getJSONArray("related").length());
    assertEquals("https://bad.news/t/456", detail.getJSONArray("related").getJSONObject(0).getString("url"));
    assertEquals(MEDIA, BadNews.media(doc, URL));
    assertThrows(IOException.class, () -> BadNews.media(doc, "https://bad.news/t/456"));
    String mp4 = "https://video.twimg.com/example/video.mp4?tag=12";
    doc.selectFirst(".expando video").attr("data-source", mp4);
    assertEquals(mp4, BadNews.media(doc, URL));
    for (String bad : new String[]{"http://video.twimg.com/a.mp4", "https://video.twimg.com.evil.org/a.mp4",
        "https://video.twimg.com:8443/a.m3u8", "https://video.twimg.com/a.html"}) {
      doc.selectFirst(".expando video").attr("data-source", bad);
      assertThrows(IOException.class, () -> BadNews.media(doc, URL));
    }
  }
}
