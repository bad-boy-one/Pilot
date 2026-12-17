package org.javpilot.mobile;

import static org.junit.Assert.*;

import org.json.*;
import org.jsoup.Jsoup;
import org.junit.Test;

public class CatalogTest {
  @Test
  public void av123CategoryBelongsToTheWork() {
    String nav = "<nav><a href='/cn/uncensored'>无码</a></nav>";
    String row = "<div class='watch__info-row'><dt>类型</dt><dd><a href='/cn/%s'>类型</a></dd></div>";
    for (String category : new String[]{"uncensored", "uncensored-leaked", "censored"}) {
      assertEquals(!category.equals("censored"), Catalog.av123Uncensored(
          Jsoup.parse(nav + String.format(row, category), Site.AV123.root())));
    }
    assertNull(Catalog.av123Uncensored(Jsoup.parse(nav, Site.AV123.root())));
  }

  @Test
  public void catalogRoutesAndEscaping() {
    assertEquals("https://fs1.app/search/A%2FB%20C/2/", Site.JABLE.listUrl("A/B C", 2, ""));
    assertEquals("https://missav.ai/cn/new?sort=today_views", Site.MISSAV.listUrl("", 1, ""));
    assertEquals("https://missav.ai/cn/new?sort=today_views&page=2", Site.MISSAV.listUrl("", 2, ""));
    assertEquals("https://missav.ai/cn/search/A%20B?page=2", Site.MISSAV.listUrl("A B", 2, ""));
    assertEquals(
        "https://javdb.com/rankings/movies?p=weekly&t=censored&page=1",
        Site.JAVDB.listUrl("", 1, "weekly"));
    assertTrue(Site.AV123.accepts("https://123av.com/cn/v/test-120"));
    assertFalse(Site.AV123.accepts("https://other.example/cn/v/test-120"));
    assertFalse(Site.AV123.accepts("https://123av.com/cn/v/test-120?x=1"));
  }

  @Test
  public void parseDistinctCatalogCardsAndPreserveEditions() throws Exception {
    String doc =
        "<div class='video-img-box'><a href='/videos/test-120/'><img data-src='/cover.jpg'></a>"
            + "<div class='detail'><a>Test edition</a></div></div>";
    JSONArray cards =
        Catalog.cards(
            Site.JABLE,
            Jsoup.parse(
                doc + doc + doc.replace("test-120/", "test-120-chinese-subtitle/"),
                Site.JABLE.root()));
    assertEquals(2, cards.length());
    assertEquals("TEST-120", cards.getJSONObject(0).getString("code"));
    assertEquals("Test edition", cards.getJSONObject(0).getString("title"));
    assertEquals("https://fs1.app/cover.jpg", cards.getJSONObject(0).getString("cover"));
    assertNotEquals(
        cards.getJSONObject(0).getString("url"), cards.getJSONObject(1).getString("url"));
  }

  @Test
  public void missAvRelatedMergesPosterAndCaptionAcrossAlternateLinks() throws Exception {
    String html = "<a href='/cn/test-120?ref=related'><img data-src='/a.jpg'></a>"
        + "<a class='text-secondary' href='/dm2/cn/test-120/'>TEST-120 Example</a>"
        + "<div class='thumbnail'><a href='/cn/test-121'><video poster='/b.jpg'></video></a></div>"
        + "<a href='/cn/test-122'>TEST-122 Example</a>"
        + "<a href='https://other.example/cn/test-123'><img src='/other.jpg'></a>"
        + "<a href='/cn/2025'>2025</a>";
    JSONArray rows = Catalog.missAvCards(Jsoup.parse(html, "https://missav.ai/cn/test-119"));
    assertEquals(3, rows.length());
    assertEquals("https://missav.ai/cn/test-120", rows.getJSONObject(0).getString("url"));
    assertEquals("TEST-120 Example", rows.getJSONObject(0).getString("title"));
    assertEquals("https://missav.ai/a.jpg", rows.getJSONObject(0).getString("cover"));
    assertEquals("https://missav.ai/b.jpg", rows.getJSONObject(1).getString("cover"));
    assertEquals("TEST-122", rows.getJSONObject(2).getString("code"));
  }

  @Test
  public void actressLinksKeepDistinctPerformersAndIgnoreUnrelatedLinks() throws Exception {
    String html = "<div class='models'><a class='model' href='/models/one/'>"
        + "<img src='/portrait.jpg' title='Person One'></a>"
        + "<a class='model' href='/models/two/'><span title='Person Two'>P</span></a>"
        + "<a href='/models/one/?ref=again'>Duplicate</a>"
        + "<a href='https://other.example/models/name/'>Other</a></div>";
    JSONArray people = Actresses.cast(Site.JABLE, Jsoup.parse(html, Site.JABLE.root()));
    assertEquals(2, people.length());
    assertEquals("Person One", people.getJSONObject(0).getString("title"));
    assertEquals("https://fs1.app/portrait.jpg", people.getJSONObject(0).getString("cover"));
    assertEquals("Person Two", people.getJSONObject(1).getString("title"));
    assertEquals("https://fs1.app/models/two/2/",
        Actresses.pageUrl(Site.JABLE, people.getJSONObject(1).getString("url"), 2));

    String link = "<a href='/cn/actresses/example'>Example</a>";
    String av = "<div class='watch__info-row'>" + link + "</div>"
        + "<footer>" + link.replace("example", "unrelated") + "</footer>";
    JSONArray cast = Actresses.cast(Site.AV123, Jsoup.parse(av, Site.AV123.root()));
    assertEquals(1, cast.length());
    assertEquals("actress", cast.getJSONObject(0).getString("kind"));
    assertEquals("https://123av.com/cn/actresses/example?page=2",
        Actresses.pageUrl(Site.AV123, cast.getJSONObject(0).getString("url"), 2));
    assertEquals("https://icdn.123av.me/images/actresses/1.jpg?v2", Actresses.avatar(Site.AV123,
        Jsoup.parse("<span class='ahero__avatar' style=\"background-image:"
            + "url('https://icdn.123av.me/images/actresses/1.jpg?v2')\"></span>")));
  }

  @Test
  public void missAvActressProfileHandlesEncodedNamesAndPaging() throws Exception {
    String html = "<nav><a href='/cn/actresses/other'>Other</a></nav>"
        + "<div class='text-secondary'><span>女优：</span>"
        + "<a href='/dm2/cn/actresses/花 名'>花 名</a>"
        + "<a href='/cn/actresses/%E8%8A%B1%20%E5%90%8D'>Same</a></div>";
    JSONArray people = Actresses.cast(Site.MISSAV, Jsoup.parse(html, Site.MISSAV.root()));
    assertEquals(1, people.length());
    String url = people.getJSONObject(0).getString("url");
    assertEquals("https://missav.ai/cn/actresses/%E8%8A%B1%20%E5%90%8D", url);
    assertEquals(url + "?page=2", Actresses.pageUrl(Site.MISSAV, url, 2));
    String card = "<div class='thumbnail'><a href='/cn/test-120'><img alt='Work'></a></div>";
    JSONObject list = Catalog.parseListing(Site.MISSAV,
        Jsoup.parse(card + "<a rel='next' href='?page=2'>Next</a>", url), 1);
    assertEquals(1, list.getJSONArray("items").length());
    assertTrue(list.getBoolean("more"));
    assertFalse(Catalog.parseListing(Site.MISSAV, Jsoup.parse(card, url), 2).getBoolean("more"));
    for (String bad : new String[]{"https://other.example/cn/actresses/a",
        "https://missav.ai/cn/test-120", url + "?page=9", url + "/extra", url + "%2Ftest"})
      assertThrows(IllegalArgumentException.class, () -> Actresses.pageUrl(Site.MISSAV, bad, 1));
  }

  @Test
  public void av123RecommendationsUseSidebarTitlesAndDistinctWorkLinks() throws Exception {
    String card = "<div class='card'><a href='/cn/v/test-119'>Other</a></div>";
    String link = "<a class='vside' href='/cn/v/test-120'>"
        + "<span class='vside__thumb' data-preview='/preview/test-120.png'>1:20</span>"
        + "<span class='vside__title'>TEST-120 Example</span></a>";
    String sidebar = "<aside class='watch-side'>" + link + link
        + link.replace("test-120", "test-120-uncensored-leaked")
        + link.replace("/cn/v/", "https://other.example/cn/v/") + "</aside>";
    JSONArray rows = Catalog.relatedCards(Site.AV123, Jsoup.parse(card + sidebar, Site.AV123.root()));
    assertEquals(2, rows.length());
    assertEquals("TEST-120 Example", rows.getJSONObject(0).getString("title"));
    assertEquals("https://123av.com/preview/test-120.png", rows.getJSONObject(0).getString("cover"));
    assertEquals("https://123av.com/cn/v/test-120-uncensored-leaked", rows.getJSONObject(1).getString("url"));
    assertEquals(1, Catalog.relatedCards(Site.AV123, Jsoup.parse(card, Site.AV123.root())).length());
  }

  @Test
  public void declaredPlayersAndProviderHosts() throws Exception {
    String packed = "eval(function(p,a,c,k,e,d){}('0=1',2,2,'source|example'.split('|')))";
    assertEquals("source=example", Streams.unpack(packed));
    String html =
        "<div class='watch__main'"
            + " x-data=\"player(JSON.parse('[{&quot;url&quot;:&quot;https://sadie-shop.site/e/demo_1&quot;}]'))\"></div>";
    assertEquals("demo_1", Streams.episodeToken(Jsoup.parse(html)));
    assertTrue(Streams.allowed(Site.JABLE, "a.mushroomtrack.com", ""));
    assertFalse(Streams.allowed(Site.JABLE, "notmushroomtrack.com", ""));
    assertTrue(Streams.allowed(Site.JABLE, "zipqo-alojns.alonestreaming.com", ""));
    assertFalse(Streams.allowed(Site.JABLE, "notalonestreaming.com", ""));
    assertFalse(Streams.allowed(Site.JABLE, "alonestreaming.com.example.org", ""));
    assertFalse(Streams.allowed(Site.MISSAV, "zipqo-alojns.alonestreaming.com", ""));
    assertFalse(Streams.allowed(Site.AV123, "other.example", "video.example"));
  }

  @Test public void av123RecoversMissingArtworkFromWorkUrlAndFallsBackToPreview() throws Exception {
    String page = "<div class='card'><a href='/cn/v/test-120'>Example</a></div>";
    String cover = Catalog.cards(Site.AV123, Jsoup.parse(page, Site.AV123.root())).getJSONObject(0).getString("cover");
    assertEquals("https://icdn.123av.me/img2/s360/28/test-120/cover.jpg", cover);
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      okhttp3.Request req = chain.request();
      assertEquals("https://123av.com/", req.header("Referer"));
      boolean missing = req.url().toString().equals(cover);
      if (!missing) assertEquals("/preview/28/test-120/preview.png", req.url().encodedPath());
      byte[] png = new byte[12];
      png[0] = (byte) 0x89; png[1] = 'P'; png[2] = 'N'; png[3] = 'G';
      return new okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1)
          .code(missing ? 404 : 200).message("fixture").body(okhttp3.ResponseBody.create(png, null)).build();
    }).build();
    assertEquals("image/png", Av123Artwork.load(client, "test-120", "https://other.example/file").mime());
    assertThrows(IllegalArgumentException.class, () -> Av123Artwork.url("../other", false));
  }

  @Test
  public void readAvBaseWork() throws Exception {
    JSONObject work =
        new JSONObject()
            .put("work_id", "test-123")
            .put("prefix", "meta")
            .put(
                "products",
                new JSONArray()
                    .put(new JSONObject().put("title", "Sample title").put("date", "2025-01-05")));
    JSONObject row = AvBase.row(work);
    assertEquals("Sample title", row.getString("title"));
    assertEquals("TEST-123", row.getString("code"));
    assertTrue(row.getString("description").contains("2025-01-05"));
    assertTrue(Site.AVBASE.accepts(row.getString("url")));
  }
}
