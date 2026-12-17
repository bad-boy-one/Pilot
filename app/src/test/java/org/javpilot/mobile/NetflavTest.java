package org.javpilot.mobile;

import static org.junit.Assert.*;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

public class NetflavTest {
  private static final Site SITE = Site.NETFLAV;
  private static final String WORK = "https://netflav.com/video?id=AbCd12ef34";

  private static Document document(String state) {
    return Jsoup.parse("<script type='application/json' id='__NEXT_DATA__'>"
        + "{\"props\":{\"initialState\":" + state + "}}</script>", SITE.root());
  }

  @Test public void onlyAllowsTheCanonicalVideoQuery() {
    assertEquals("https://netflav.com/all?page=2", SITE.listUrl("", 2, ""));
    assertEquals("https://netflav.com/search?type=title&keyword=A%20B%26C&page=3",
        SITE.listUrl("A B&C", 3, ""));
    assertTrue(SITE.accepts(WORK));
    for (String invalid : new String[]{"/video", "/video?id=", "/video?id=a&id=b",
        "/video?id=a%2Fb", "/video?id=a#x", "/all?id=a", "/video?next=abc"})
      assertFalse(SITE.accepts(SITE.root() + invalid));
    assertFalse(SITE.accepts(WORK.replace("netflav.com", "other.example")));
    assertFalse(SITE.accepts(WORK.replace("https://", "https://user@")));
    assertFalse(Site.JAVDB.accepts("https://javdb.com/v/a?id=1"));
  }

  @Test public void trendingRoutesUseExplicitPagesAndOnlySupportedMonths() {
    assertEquals("https://netflav.com/trending?page=1", SITE.listUrl("", 1, "all"));
    assertEquals("https://netflav.com/trending?page=2", SITE.listUrl("", 2, "all"));
    for (int month = 1; month <= 6; month++) {
      assertEquals("https://netflav.com/trending?range=month&value=" + month + "&page=3",
          SITE.listUrl("", 3, "month" + month));
    }
    for (String period : new String[]{"daily", "weekly", "monthly", "month0", "month7", "month1&page=2"})
      assertThrows(IllegalArgumentException.class, () -> SITE.listUrl("", 1, period));
    assertThrows(IllegalArgumentException.class, () -> Site.JAVDB.listUrl("", 1, "month1"));
  }

  @Test public void trendingUsesItsOwnOrderPageAndPosters() throws Exception {
    Document page = document("""
        {"all":{"docs":[{"videoId":"other","title":"not ranked"}]},
         "trending":{"page":2,"pages":3,"docs":[
            {"videoId":"B","title":"First","views":2,"preview_hp":"data:image/png;base64,AA==",
             "video":{"videoId":"B","preview":"https://img.example/b.jpg"}},
            {"videoId":"A","title":"Second","views":8,"preview_hp":"https://img.example/a.jpg"},
            {"videoId":"B","title":"duplicate"},
            {"videoId":"C","title":"Third","video":{"videoId":"X","preview":"https://img.example/x.jpg"}}]}}
        """);
    JSONObject result = Netflav.trending(page, 2);
    assertTrue(result.getBoolean("more"));
    JSONArray rows = result.getJSONArray("items");
    assertEquals(3, rows.length());
    assertEquals("https://netflav.com/video?id=B", rows.getJSONObject(0).getString("url"));
    assertEquals("https://img.example/b.jpg", rows.getJSONObject(0).getString("cover"));
    assertEquals("https://img.example/a.jpg", rows.getJSONObject(1).getString("cover"));
    assertEquals("", rows.getJSONObject(2).getString("cover"));
    assertThrows(IOException.class, () -> Netflav.trending(page, 1));
    assertThrows(IOException.class, () -> Netflav.trending(document("{\"all\":{\"docs\":[]}}"), 1));
    Document last = document("""
        {"trending":{"page":3,"pages":3,"docs":[{"videoId":"Z","title":"Last"}]}}
        """);
    assertFalse(Netflav.trending(last, 3).getBoolean("more"));
  }

  @Test public void paginatesWithoutRepeatingMobileLinksOrUsingVideoPreviews() throws Exception {
    String state = """
        {"search":{},"all":{"page":2,"pages":3,"docs":[
          {"videoId":"AbCd12ef34","title":"Original","title_zh":"示例","code":"fc2-ppv 1234567",
           "preview":"https://img.example/cover.jpg","previewVideo":"https://img.example/trailer.m3u8"},
          {"videoId":"AbCd12ef34","title":"duplicate"},
          {"videoId":"bad&id=b","title":"skip"},
          {"videoId":"deleted","title":"removed","isDeleted":true},
          {"videoId":"Other","title_zh":null,"title":"ABC-123","preview":"http://img.example/insecure",
           "preview_hp":"https://img.example/backup.jpg"}]}}
        """;
    JSONObject page = Catalog.parseListing(SITE, document(state), 2);
    assertTrue(page.getBoolean("more"));
    JSONArray items = page.getJSONArray("items");
    assertEquals(2, items.length());
    JSONObject first = items.getJSONObject(0);
    assertEquals(WORK, first.getString("url"));
    assertEquals("NETFLAV", first.getString("source"));
    assertEquals("示例", first.getString("title"));
    assertEquals("FC2-PPV-1234567", first.getString("code"));
    assertEquals("https://img.example/cover.jpg", first.getString("cover"));
    assertEquals("ABC-123", items.getJSONObject(1).getString("code"));
    assertEquals("https://img.example/backup.jpg", items.getJSONObject(1).getString("cover"));
    assertThrows(IOException.class, () -> Catalog.parseListing(SITE, document(state), 1));
  }

  @Test public void emptySearchDiffersFromMissingOrBrokenState() throws Exception {
    JSONObject empty = Netflav.listing(document(
        "{\"search\":{\"docs\":[],\"page\":1,\"pages\":0}}"), 1);
    assertFalse(empty.getBoolean("more"));
    assertEquals(0, empty.getJSONArray("items").length());
    for (String bad : new String[]{"{}", "{\"all\":{\"docs\":[{}]}}", "{\"all\":{\"isError\":true}}"})
      assertThrows(IOException.class, () -> Netflav.listing(document(bad), 1));
  }

  @Test public void validatesDetailsDeduplicatesRelatedAndPagesCast() throws Exception {
    Document doc = document("""
        {"video":{"data":{"videoId":"AbCd12ef34","title":"ABC-123","videoDate":"2025-07-01T00:00:00Z",
          "description":"Example","related1":[{"videoId":"AbCd12ef34","title":"self"},
            {"videoId":"Other","title":"one"}],
          "related2":[{"videoId":"Other","title":"duplicate"},{"videoId":"Third","title":"two"}]}}}
        """);
    doc.body().append("<a href='/all?actress=Test%20Name'>Test Name</a>".repeat(2)
        + "<a href='/all?actress=foo&amp;next=bad'>Skip</a>");
    JSONObject detail = Netflav.detail(doc, WORK);
    assertTrue(detail.getString("description").contains("2025-07-01"));
    assertEquals(2, detail.getJSONArray("related").length());
    JSONArray cast = detail.getJSONArray("actresses");
    assertEquals(1, cast.length());
    String profile = cast.getJSONObject(0).getString("url");
    assertEquals("https://netflav.com/all?actress=Test%20Name&page=2", Actresses.pageUrl(SITE, profile, 2));
    assertThrows(IllegalArgumentException.class, () -> Actresses.pageUrl(SITE, profile + "&page=3", 2));
    assertThrows(IOException.class, () -> Netflav.detail(doc, WORK + "x"));
  }
}
