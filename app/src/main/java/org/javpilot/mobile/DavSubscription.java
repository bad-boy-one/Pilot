package org.javpilot.mobile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import okhttp3.*;
import org.json.JSONObject;

/** A single encrypted sidecar. The device Keystore cannot be shared across installations. */
final class DavSubscription {
  private static final int MAX_BYTES = 96 * 1024;
  private static final SecureRandom RANDOM = new SecureRandom();
  static final Link NONE = new Link("", 0);

  record Link(String url, long changed) implements Comparable<Link> {
    @Override public int compareTo(Link other) {
      int order = Long.compare(changed, other.changed);
      if (order != 0) return order;
      // A deletion wins a tie. Use a stable order for simultaneous replacements.
      if (url.isEmpty() != other.url.isEmpty()) return url.isEmpty() ? 1 : -1;
      return url.compareTo(other.url);
    }
    @Override public String toString() { return "Subscription(" + changed + ")"; }
  }

  interface Merge { Link apply(Link remote) throws Exception; }

  private static Cipher cipher(int mode, String password, byte[] salt, byte[] iv) throws Exception {
    PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 210_000, 256);
    try {
      byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
      cipher.updateAAD("pilot/proxy-subscription-v1".getBytes(StandardCharsets.UTF_8));
      return cipher;
    } finally {
      spec.clearPassword();
    }
  }

  static byte[] seal(Link link, String password) throws Exception {
    byte[] salt = new byte[16], iv = new byte[12];
    RANDOM.nextBytes(salt);
    RANDOM.nextBytes(iv);
    byte[] plain = new JSONObject().put("url", link.url()).put("changed", link.changed())
        .toString().getBytes(StandardCharsets.UTF_8);
    byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(plain);
    Base64.Encoder encoder = Base64.getEncoder();
    return new JSONObject().put("version", 1).put("salt", encoder.encodeToString(salt))
        .put("iv", encoder.encodeToString(iv)).put("data", encoder.encodeToString(encrypted))
        .toString().getBytes(StandardCharsets.UTF_8);
  }

  static Link open(byte[] bytes, String password) throws IOException {
    try {
      JSONObject doc = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
      Base64.Decoder decoder = Base64.getDecoder();
      byte[] salt = decoder.decode(doc.getString("salt")), iv = decoder.decode(doc.getString("iv"));
      if (doc.getInt("version") != 1 || salt.length != 16 || iv.length != 12) throw new IOException();
      byte[] data = cipher(Cipher.DECRYPT_MODE, password, salt, iv).doFinal(decoder.decode(doc.getString("data")));
      JSONObject plain = new JSONObject(new String(data, StandardCharsets.UTF_8));
      Link link = new Link(plain.getString("url"), plain.getLong("changed"));
      if (link.changed() <= 0 || link.changed() == Long.MAX_VALUE) throw new IOException();
      if (!link.url().isEmpty()) ProxySubscription.validateUrl(link.url());
      return link;
    } catch (Exception invalid) {
      throw new IOException("无法解密或验证订阅链接，请检查各设备的 WebDAV 密码是否一致");
    }
  }

  static String sync(OkHttpClient client, Request.Builder builder, String password, Merge merge) throws Exception {
    if (password.isEmpty()) return "";
    HttpUrl file = DavFavorites.pilotFile(builder.build().url()).resolve("proxy-subscription.json");
    Request get = builder.url(file).get().build();
    for (int attempt = 0; attempt < 3; attempt++) {
      Link remote = NONE;
      String etag = null, modified = null;
      byte[] bytes = null;
      try (Response response = client.newCall(get).execute()) {
        if (response.code() == 200) {
          if (response.body() == null || response.body().source().request(MAX_BYTES + 1L))
            throw new IOException("云端订阅文件无效或过大");
          bytes = response.body().bytes();
          etag = response.header("ETag");
          modified = response.header("Last-Modified");
        } else if (response.code() != 404 && response.code() != 409) {
          throw DavFavorites.failure(response.code());
        }
      }
      if (bytes != null) remote = open(bytes, password);
      Link winner = merge.apply(remote);
      if (winner.equals(NONE)) return "";
      if (winner.equals(remote)) return remote.url().isEmpty() ? "订阅链接已删除" : "订阅链接已同步";
      Request.Builder put = get.newBuilder().put(RequestBody.create(seal(winner, password),
          MediaType.get("application/json; charset=utf-8")));
      if (bytes == null) put.header("If-None-Match", "*");
      else if (etag != null && !etag.startsWith("W/")) put.header("If-Match", etag);
      else if (modified != null) put.header("If-Unmodified-Since", modified);
      try (Response response = client.newCall(put.build()).execute()) {
        if (response.isSuccessful()) return winner.url().isEmpty() ? "订阅链接已删除" : "订阅链接已加密保存";
        if (response.code() == 412) continue;
        if (response.code() != 404 && response.code() != 409) throw DavFavorites.failure(response.code());
      }
      Request mkdir = get.newBuilder().url(file.resolve("./")).method("MKCOL", null).build();
      try (Response response = client.newCall(mkdir).execute()) {
        if (!response.isSuccessful() && response.code() != 405) throw DavFavorites.failure(response.code());
      }
    }
    throw new IOException("云端订阅文件已变更，请重新同步");
  }
}
