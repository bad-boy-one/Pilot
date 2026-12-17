package org.javpilot.mobile;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

final class FavoriteImages {
  static final String HOST = "favorite-images.invalid";
  static final String CATALOG_HOST = "catalog-images.invalid";
  static final long FRESH = TimeUnit.DAYS.toMillis(90);
  static final long COVER_FRESH = TimeUnit.DAYS.toMillis(30);
  static final int MAX_IMAGE = 8 * 1024 * 1024;
  static final long MAX_CACHE = 100L * 1024 * 1024;
  static final long MAX_COVERS = 200L * 1024 * 1024;
  private static final Map<File, Long> sizes = new HashMap<>();
  private final Set<File> refreshing = ConcurrentHashMap.newKeySet();
  private static final Object[] LOCKS = new Object[16];
  static { Arrays.setAll(LOCKS, i -> new Object()); }

  interface Loader { Av123Artwork.Image load() throws IOException; }

  // Only raster image bytes are written. The file date records the last successful fetch.
  Av123Artwork.Image get(File directory, String key, Loader loader, Executor executor) throws IOException {
    long started = PageCacheStorage.generation;
    String name = filename(key);
    synchronized (LOCKS[Character.digit(name.charAt(0), 16)]) {
      File file = new File(directory, name);
      long age = System.currentTimeMillis() - file.lastModified();
      Av123Artwork.Image cached = read(file);
      if (cached == null) return downloadAndStore(started, file, loader);
      long lifetime = directory.getName().equals(PageCacheStorage.COVERS) ? COVER_FRESH : FRESH;
      if ((age < 0 || age >= lifetime) && refreshing.add(file)) {
        try {
          executor.execute(() -> {
            try {
              if (started == PageCacheStorage.generation) downloadAndStore(started, file, loader);
            } catch (IOException | RuntimeException ignored) {
              // Keep serving the previous image when refresh fails.
            } finally { refreshing.remove(file); }
          });
        } catch (RejectedExecutionException full) { refreshing.remove(file); }
      }
      return cached;
    }
  }

  private static Av123Artwork.Image downloadAndStore(long started, File file, Loader loader) throws IOException {
    Av123Artwork.Image fresh = loader.load();
    File directory = file.getParentFile();
    try {
      synchronized (PageCacheStorage.class) {
        if (started != PageCacheStorage.generation) return fresh;
        long previous = file.length();
        PageCacheStorage.store(started, file.toPath(), fresh.bytes());
        // Avoid scanning thousands of covers on every download. Recount before eviction.
        Long size = sizes.get(directory);
        if (size == null || size + fresh.bytes().length - previous > limit(directory)) trim(directory);
        else sizes.put(directory, size + fresh.bytes().length - previous);
      }
    } catch (IOException ignored) { /* A full disk must not hide a downloaded image. */ }
    return fresh;
  }

  private static String filename(String key) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      StringBuilder name = new StringBuilder();
      for (byte b : hash) name.append(Character.forDigit((b & 255) >> 4, 16)).append(Character.forDigit(b & 15, 16));
      return name.append(".img").toString();
    } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
  }

  private static Av123Artwork.Image read(File file) {
    long size = file.length();
    if (size < 12 || size > MAX_IMAGE) return null;
    try { return raster(Files.readAllBytes(file.toPath())); }
    catch (IOException ignored) { return null; }
  }

  private static long limit(File directory) {
    return directory.getName().equals(PageCacheStorage.COVERS) ? MAX_COVERS : MAX_CACHE;
  }

  static void trim(File directory) {
    File[] images = directory.listFiles((dir, name) -> name.endsWith(".img"));
    if (images == null) return;
    long size = 0;
    for (File file : images) size += file.length();
    long limit = limit(directory);
    if (size > limit) {
      Arrays.sort(images, Comparator.comparingLong(File::lastModified));
      for (File file : images) {
        long length = file.length();
        if (file.delete()) size -= length;
        if (size <= limit * 95 / 100) break;
      }
    }
    sizes.put(directory, size);
  }

  static Av123Artwork.Image raster(byte[] bytes) throws IOException {
    if (bytes.length >= 12 && bytes.length <= MAX_IMAGE) {
      String head = new String(bytes, 0, 12, StandardCharsets.ISO_8859_1);
      if (head.startsWith("\u00ff\u00d8\u00ff")) return new Av123Artwork.Image("image/jpeg", bytes);
      if (head.startsWith("\u0089PNG\r\n\u001a\n")) return new Av123Artwork.Image("image/png", bytes);
      if (head.startsWith("RIFF") && head.endsWith("WEBP")) return new Av123Artwork.Image("image/webp", bytes);
      if (head.startsWith("GIF87a") || head.startsWith("GIF89a")) return new Av123Artwork.Image("image/gif", bytes);
      if (head.endsWith("ftypavif") || head.endsWith("ftypavis")) return new Av123Artwork.Image("image/avif", bytes);
    }
    throw new IOException("不支持的图片格式");
  }

  static Av123Artwork.Image download(String source) throws IOException {
    HttpUrl url = source == null ? null : HttpUrl.parse(source);
    if (url == null || !url.isHttps() || url.port() != 443 || !url.username().isEmpty()
        || !url.password().isEmpty() || !url.host().contains(".") || url.host().matches("[0-9.]+")
        || url.host().contains(":")) throw new IOException("图片地址无效");
    OkHttpClient client = Network.client(url.host(), url.host()::equals).newBuilder()
        .followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build();
    Request request = new Request.Builder().url(url).header("User-Agent", Network.UA).build();
    try (Response response = client.newCall(request).execute()) {
      Network.checkStatus(response);
      ResponseBody body = response.body();
      if (body == null || body.source().request(MAX_IMAGE + 1L)) throw new IOException("图片大小无效");
      return raster(body.bytes());
    }
  }
}
