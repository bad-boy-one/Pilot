package org.javpilot.mobile;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import org.json.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CacheAndDavTest {
  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  private final FavoriteImages images = new FavoriteImages();

  @Test public void clearingCoversLeavesFavoritesAndRankingsIntact() throws Exception {
    File root = temporary.newFolder();
    long started = PageCacheStorage.generation;
    for (String dir : new String[]{PageCacheStorage.COVERS, PageCacheStorage.IMAGES, PageCacheStorage.RANKINGS})
      PageCacheStorage.store(started, root.toPath().resolve(dir).resolve("test"), new byte[20]);
    assertEquals(20, PageCacheStorage.usage(root).getLong("covers"));
    assertThrows(IOException.class, () -> PageCacheStorage.clear(root, "../"));
    PageCacheStorage.clear(root, "covers");
    JSONObject usage = PageCacheStorage.usage(root);
    assertEquals(0, usage.getLong("covers"));
    assertEquals(20, usage.getLong("images"));
    assertEquals(20, usage.getLong("rankings"));
    PageCacheStorage.clear(root, "images");
    assertEquals(0, PageCacheStorage.usage(root).getLong("images"));
    assertEquals(20, PageCacheStorage.usage(root).getLong("rankings"));
  }

  @Test public void managementCountsAndClearsOnlyOwnedStoresAndRejectsLateWrites() throws Exception {
    File root = temporary.newFolder();
    var image = new File(root, PageCacheStorage.IMAGES + "/a.img").toPath();
    var ranking = new File(root, PageCacheStorage.RANKINGS + "/a.json").toPath();
    var other = new File(root, "saved").toPath();
    java.nio.file.Files.write(other, new byte[]{42});
    long started = PageCacheStorage.generation;
    PageCacheStorage.store(started, image, new byte[123]);
    PageCacheStorage.store(started, ranking, new byte[456]);
    JSONObject usage = PageCacheStorage.usage(root);
    assertEquals(123, usage.getLong("images"));
    assertEquals(456, usage.getLong("rankings"));
    PageCacheStorage.clear(root);
    PageCacheStorage.store(started, image, new byte[234]);
    assertEquals(0, PageCacheStorage.usage(root).getLong("images"));
    assertEquals(0, PageCacheStorage.usage(root).getLong("rankings"));
    assertArrayEquals(new byte[]{42}, java.nio.file.Files.readAllBytes(other));
    PageCacheStorage.clear(root);
    PageCacheStorage.store(PageCacheStorage.generation, image, new byte[42]);
    assertEquals(42, PageCacheStorage.usage(root).getLong("images"));
  }

  @Test public void favoriteArtworkSurvivesRestartAndRefreshFailure() throws Exception {
    File dir = temporary.newFolder();
    byte[] first = new byte[13];
    first[0] = (byte) 0xff; first[1] = (byte) 0xd8; first[2] = (byte) 0xff;
    byte[] second = first.clone();
    second[12] = 1;
    FavoriteImages.Loader offline = () -> { throw new IOException("offline"); };
    FavoriteImages.Loader unexpected = () -> { throw new AssertionError("fresh image was downloaded again"); };
    images.get(dir, "image-A", () -> FavoriteImages.raster(first), Runnable::run);
    assertArrayEquals(first, new FavoriteImages().get(new File(dir.getPath()), "image-A", unexpected, Runnable::run).bytes());
    assertThrows(IOException.class, () -> images.get(dir, "image-B", offline, Runnable::run));

    File image = dir.listFiles()[0];
    assertTrue(image.setLastModified(System.currentTimeMillis() - FavoriteImages.FRESH - 1000));
    assertArrayEquals(first, images.get(dir, "image-A", offline, Runnable::run).bytes());
    assertArrayEquals(first, images.get(dir, "image-A", () -> FavoriteImages.raster(second), Runnable::run).bytes());
    assertArrayEquals(second, images.get(dir, "image-A", unexpected, Runnable::run).bytes());
    java.nio.file.Files.write(image.toPath(), new byte[13]);
    assertArrayEquals(first, images.get(dir, "image-A", () -> FavoriteImages.raster(first), Runnable::run).bytes());
  }

  @Test public void staleCoverRefreshIsDeduplicatedAndCancelledByClear() throws Exception {
    File root = temporary.newFolder(), covers = new File(root, PageCacheStorage.COVERS);
    File favorites = new File(root, PageCacheStorage.IMAGES);
    byte[] bytes = "GIF89a123456".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    FavoriteImages.Loader load = () -> FavoriteImages.raster(bytes);
    var jobs = new java.util.ArrayList<Runnable>();
    for (File dir : new File[]{covers, favorites}) {
      images.get(dir, "key", load, jobs::add);
      assertTrue(dir.listFiles()[0].setLastModified(System.currentTimeMillis() - FavoriteImages.COVER_FRESH - 1000));
    }
    images.get(favorites, "key", load, jobs::add);
    assertTrue(jobs.isEmpty());
    for (int i = 0; i < 2; i++)
      assertArrayEquals(bytes, images.get(covers, "key", load, jobs::add).bytes());
    assertEquals(1, jobs.size());
    PageCacheStorage.clear(root, "covers");
    jobs.get(0).run();
    assertEquals(0, PageCacheStorage.usage(root).getLong("covers"));
  }

  @Test public void favoriteArtworkRemovesOldestFilesWhenFull() throws Exception {
    File dir = temporary.newFolder();
    File old = new File(dir, "old.img"), recent = new File(dir, "recent.img");
    try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(old, "rw")) {
      f.setLength(FavoriteImages.MAX_CACHE);
    }
    assertTrue(old.setLastModified(System.currentTimeMillis() - 60000));
    java.nio.file.Files.write(recent.toPath(), new byte[16]);
    FavoriteImages.trim(dir);
    assertFalse(old.exists());
    assertTrue(recent.exists());
  }

  @Test public void cacheIsPerDaySourcePeriodAndPage() throws Exception {
    File directory = temporary.newFolder();
    LocalDate day = LocalDate.of(2026, 12, 8);
    AtomicInteger calls = new AtomicInteger();
    RankingCache.Loader load = () -> new JSONObject().put("items", new JSONArray().put(calls.incrementAndGet()));
    for (int i = 0; i < 2; i++)
      assertEquals(1, RankingCache.get(directory, Site.JAVDB, "daily", 1, day, load).getJSONArray("items").getInt(0));
    RankingCache.get(directory, Site.JAVDB, "daily", 2, day, load);
    RankingCache.get(directory, Site.JAVDB, "weekly", 1, day, load);
    RankingCache.get(directory, Site.JAVMENU, "daily", 1, day, load);
    LocalDate tomorrow = day.plusDays(1);
    JSONObject stale = RankingCache.get(directory, Site.JAVDB, "daily", 1, tomorrow,
        () -> { throw new IOException("offline"); });
    assertEquals(day.toString(), stale.getString("cachedDay"));
    assertEquals(5, RankingCache.get(directory, Site.JAVDB, "daily", 1, tomorrow, load).getJSONArray("items").getInt(0));
  }

  private static final String DEVICE = "9f423ece-ebbf-48ad-8828-41ff35c39aa1";

  private static Response reply(Request request, int status, String body) {
    return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
        .code(status).body(ResponseBody.create(body, null)).build();
  }

  @Test public void importsLegacyFileWithoutETag() throws Exception {
    HttpUrl url = DavFavorites.fileUrl("https://dav.example/base/");
    assertEquals(url, DavFavorites.fileUrl("https://dav.example/base"));
    assertThrows(IOException.class, () -> DavFavorites.fileUrl("http://dav.example/"));
    HttpUrl pilot = DavFavorites.pilotFile(url);
    assertEquals(pilot, DavFavorites.pilotFile(DavFavorites.fileUrl("https://dav.example/base/pilot/")));
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      Request req = chain.request();
      assertEquals("GET", req.method());
      return reply(req, req.url().equals(url) ? 200 : 404, "{\"version\":1,\"entries\":[]}");
    }).build();
    JSONObject legacy = DavFavorites.read(client, new Request.Builder().url(url), DEVICE);
    assertTrue(legacy.getBoolean("exists"));
    assertEquals(1, legacy.getJSONObject("document").getInt("version"));
  }

  @Test public void listsOnlyDeviceFoldersWithinJournal() throws Exception {
    String root = "/dav/pilot/favorites-v2/";
    String xml = "<d:multistatus xmlns:d='DAV:'>";
    for (String href : new String[]{root, root + DEVICE + "/", "/other/" + DEVICE, root + "other.json"})
      xml += "<d:response><d:href>" + href + "</d:href></d:response>";
    final String listing = xml + "</d:multistatus>";
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      Request req = chain.request();
      assertEquals(root, req.url().encodedPath());
      assertEquals("PROPFIND", req.method());
      assertEquals("1", req.header("Depth"));
      return reply(req, 207, listing);
    }).build();
    JSONArray devices = DavFavorites.devices(client, new Request.Builder().url(DavFavorites.fileUrl("https://dav.example/dav/")));
    assertEquals(1, devices.length());
    assertEquals(DEVICE, devices.getString(0));
  }

  @Test public void createsFoldersAndAppendsWithoutETag() throws Exception {
    HttpUrl url = DavFavorites.fileUrl("https://dav.example/dav/");
    String folder = "/dav/pilot/favorites-v2/" + DEVICE + "/";
    AtomicInteger step = new AtomicInteger();
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      Request req = chain.request();
      int i = step.getAndIncrement();
      if (i >= 1 && i <= 3) {
        assertEquals("MKCOL", req.method());
        assertNull(req.header("If-None-Match"));
        assertEquals(new String[]{"/dav/pilot/", "/dav/pilot/favorites-v2/", folder}[i-1], req.url().encodedPath());
        return reply(req, i == 1 ? 405 : 201, "");
      }
      assertEquals("PUT", req.method());
      assertEquals(folder + "1.json", req.url().encodedPath());
      assertEquals("*", req.header("If-None-Match"));
      assertNull(req.header("If-Match"));
      return reply(req, i == 0 ? 409 : i == 4 ? 201 : 412, "");
    }).build();
    JSONObject args = new JSONObject().put("profile", DEVICE).put("number", 1).put("document", new JSONObject());
    assertFalse(DavFavorites.append(client, new Request.Builder().url(url), args).getBoolean("conflict"));
    assertTrue(DavFavorites.append(client, new Request.Builder().url(url), args).getBoolean("conflict"));
    assertEquals(6, step.get());
    assertThrows(IOException.class, () -> DavFavorites.append(client, new Request.Builder().url(url), args.put("profile", "../")));
  }
}
