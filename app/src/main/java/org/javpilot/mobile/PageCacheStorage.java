package org.javpilot.mobile;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.json.JSONException;
import org.json.JSONObject;

final class PageCacheStorage {
  static final String IMAGES = "favorite-images-v1", COVERS = "catalog-images-v1", RANKINGS = "rankings-v1";
  static volatile long generation;

  // Downloads run outside this lock. Results from before a clear must not refill the cache.
  static synchronized void store(long started, Path file, byte[] data) throws IOException {
    if (started != generation) return;
    Files.createDirectories(file.getParent());
    Path tmp = Files.createTempFile(file.getParent(), "cache-", ".tmp");
    try {
      Files.write(tmp, data);
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally { Files.deleteIfExists(tmp); }
  }

  static synchronized JSONObject usage(File root) throws IOException, JSONException {
    return new JSONObject().put("images", files(root, IMAGES, false))
        .put("covers", files(root, COVERS, false))
        .put("rankings", files(root, RANKINGS, false)).put("pages", Catalog.recentPageCount());
  }

  static synchronized void clear(File root) throws IOException {
    clear(root, "");
  }

  static synchronized void clear(File root, String category) throws IOException {
    boolean all = category.isEmpty();
    if (!all && !category.equals("details") && !category.equals("images")
        && !category.equals("covers") && !category.equals("rankings"))
      throw new IOException("缓存类型无效");
    generation++;
    if (all || category.equals("details")) Catalog.clearRecentPages();
    if (all || category.equals("images")) files(root, IMAGES, true);
    if (all || category.equals("covers")) files(root, COVERS, true);
    if (all || category.equals("rankings")) files(root, RANKINGS, true);
  }

  // The native stores are flat directories owned by the app. Never traverse the WebView profile.
  private static long files(File root, String name, boolean clear) throws IOException {
    Path directory = root.toPath().resolve(name);
    if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return 0;
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("无法读取缓存目录");
    long bytes = 0;
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
      for (Path file : entries) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
        if (clear) Files.delete(file);
        else bytes += Files.size(file);
      }
    }
    return bytes;
  }
}
