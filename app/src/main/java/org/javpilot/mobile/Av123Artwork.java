package org.javpilot.mobile;

import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

final class Av123Artwork {
  static final String PREFIX = "/covers/123av/";
  private static final String HOST = "icdn.123av.me";
  private static final int MAX_BYTES = 8 * 1024 * 1024;

  static String url(String slug, boolean preview) {
    if (!slug.matches("[A-Za-z0-9_-]{1,160}")) throw new IllegalArgumentException("作品地址无效");
    try {
      // The CDN uses the first byte of the slug's MD5 as its directory name.
      byte prefix = MessageDigest.getInstance("MD5").digest(slug.getBytes(StandardCharsets.UTF_8))[0];
      String work = String.format(Locale.ROOT, "%02x/%s", prefix & 255, slug);
      return "https://" + HOST + (preview ? "/preview/" + work + "/preview.png" : "/img2/s360/" + work + "/cover.jpg");
    } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
  }

  record Image(String mime, byte[] bytes) {
    WebResourceResponse response() {
      return new WebResourceResponse(mime, null, 200, "OK",
          java.util.Collections.singletonMap("X-Content-Type-Options", "nosniff"), new ByteArrayInputStream(bytes));
    }
  }

  static Image load(OkHttpClient client, String slug, String asset) throws IOException {
    String cover = url(slug, false);
    LinkedHashSet<String> candidates = new LinkedHashSet<>();
    String cdn = "https://icdn.123av.me/";
    String work = "[a-f0-9]{2}/[a-zA-Z0-9_-]{1,160}/";
    String path = asset != null && asset.length() < 512 && asset.startsWith(cdn) ? asset.substring(cdn.length()) : "";
    if (path.matches("img2/(?:s\\d+/)?" + work + "cover(?:-t)?\\.(?:jpg|webp|png)")) candidates.add(asset);
    candidates.add(cover);
    if (path.matches("preview/" + work + "preview\\.png")) candidates.add(asset);
    candidates.add(url(slug, true));
    for (String candidate : candidates) {
      Request req = new Request.Builder().url(candidate).header("User-Agent", Network.UA)
          .header("Referer", Site.AV123.root() + "/").build();
      try (Response r = client.newCall(req).execute()) {
        if (r.code() == 404) continue;
        Network.checkStatus(r);
        if (r.body() == null || r.body().source().request(MAX_BYTES + 1L)) throw new IOException("封面大小无效");
        byte[] bytes = r.body().bytes();
        if (bytes.length >= 12) {
          if (bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff)
            return new Image("image/jpeg", bytes);
          if (bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G')
            return new Image("image/png", bytes);
          if (new String(bytes, 0, 4, StandardCharsets.US_ASCII).equals("RIFF") &&
              new String(bytes, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return new Image("image/webp", bytes);
          if (candidate.startsWith(cdn + "preview/") && new String(bytes, 4, 4, StandardCharsets.US_ASCII).equals("ftyp"))
            return firstFrame(bytes);
        }
      }
    }
    throw new IOException("无法读取作品封面");
  }

  private static Image firstFrame(byte[] clip) throws IOException {
    MediaMetadataRetriever reader = new MediaMetadataRetriever();
    try {
      reader.setDataSource(new MediaDataSource() {
        @Override public int readAt(long offset, byte[] dest, int start, int size) {
          if (size == 0) return 0;
          if (offset < 0 || offset >= clip.length) return -1;
          int count = Math.min(size, clip.length - (int) offset);
          System.arraycopy(clip, (int) offset, dest, start, count);
          return count;
        }
        @Override public long getSize() { return clip.length; }
        @Override public void close() {}
      });
      Bitmap frame = android.os.Build.VERSION.SDK_INT >= 27
          ? reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
          : reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
      if (frame == null) throw new IOException("预览无画面");
      try {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!frame.compress(Bitmap.CompressFormat.JPEG, 85, out)) throw new IOException("无法生成封面");
        return new Image("image/jpeg", out.toByteArray());
      } finally { frame.recycle(); }
    } finally { reader.release(); }
  }

  static Image load(String slug, String asset) throws IOException {
    OkHttpClient client = Network.client(HOST, HOST::equals).newBuilder()
        .callTimeout(15, TimeUnit.SECONDS).followRedirects(false).build();
    return load(client, slug, asset);
  }

  static WebResourceResponse response(String slug, String asset) throws IOException {
    return load(slug, asset).response();
  }
}
