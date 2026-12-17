package org.javpilot.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

final class DavFavorites {
  static final int MAX_BYTES = 3 * 1024 * 1024;
  static final String FILE = "jav-pilot-favorites.json";
  private static final String DEVICE_ID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
  private static final String KEY = "javpilot.dav.password.v1";
  private final SharedPreferences prefs;
  private final OkHttpClient http = new OkHttpClient.Builder().followRedirects(false)
      .followSslRedirects(false).callTimeout(30, TimeUnit.SECONDS).build();

  DavFavorites(Context context) { prefs = context.getSharedPreferences("dav", Context.MODE_PRIVATE); }

  static HttpUrl fileUrl(String directory) throws IOException {
    HttpUrl url = HttpUrl.parse(directory);
    if (url == null || !url.isHttps() || !url.username().isEmpty() || !url.password().isEmpty()
        || url.query() != null || url.fragment() != null) throw new IOException("请输入 HTTPS WebDAV 目录地址");
    return url.newBuilder().addPathSegment(FILE).build();
  }

  // Accept both a WebDAV base directory and a URL already pointing at pilot/.
  static HttpUrl pilotFile(HttpUrl directFile) {
    int last = directFile.pathSize() - 1;
    if (last > 0 && "pilot".equals(directFile.pathSegments().get(last - 1))) return directFile;
    return directFile.newBuilder().setPathSegment(last, "pilot").addPathSegment(FILE).build();
  }

  synchronized JSONObject settings() throws Exception {
    return new JSONObject().put("directory", prefs.getString("directory", ""))
        .put("profile", prefs.getString("profile", ""))
        .put("syncSubscription", prefs.getBoolean("syncSubscription", true))
        .put("username", prefs.getString("username", "")).put("hasPassword", prefs.contains("secret"));
  }

  synchronized JSONObject save(JSONObject args) throws Exception {
    String directory = args.getString("directory").trim(), user = args.optString("username").trim();
    fileUrl(directory);
    String password = args.optString("password");
    boolean changed = !directory.equals(prefs.getString("directory", ""))
        || !user.equals(prefs.getString("username", ""));
    SharedPreferences.Editor edit = prefs.edit();
    if (!password.isEmpty()) {
      LocalSecrets.write(edit, KEY, password);
    } else if (changed) {
      edit.remove("secret").remove("iv");
    }
    if (args.has("syncSubscription")) edit.putBoolean("syncSubscription", args.getBoolean("syncSubscription"));
    if (changed || !password.isEmpty() || !prefs.contains("profile")) {
      edit.putString("directory", directory).putString("username", user)
          .putString("profile", UUID.randomUUID().toString());
    }
    if (!edit.commit()) throw new IOException("连接设置保存失败");
    return settings();
  }

  private Request.Builder request() throws Exception {
    return request(prefs.contains("secret") ? LocalSecrets.read(prefs, KEY) : "");
  }

  private Request.Builder request(String password) throws IOException {
    Request.Builder builder = new Request.Builder().url(fileUrl(prefs.getString("directory", "")));
    String user = prefs.getString("username", "");
    if (!user.isEmpty()) {
      builder.header("Authorization", Credentials.basic(user, password, StandardCharsets.UTF_8));
    }
    return builder;
  }

  synchronized JSONObject subscription(JSONObject args, AppProxy proxy) throws Exception {
    checkProfile(args);
    JSONObject result = new JSONObject().put("message", "");
    if (!prefs.getBoolean("syncSubscription", true) || !prefs.contains("secret")) return result;
    String password = LocalSecrets.read(prefs, KEY);
    return result.put("message", DavSubscription.sync(http, request(password), password, proxy::mergeLink));
  }

  static IOException failure(int status) {
    if (status == 401 || status == 403) return new IOException("WebDAV 拒绝访问，请检查账号、应用密码和目录权限（HTTP "+status+"）");
    if (status == 409 || status == 404) return new IOException("WebDAV 基础目录不存在，请检查地址和建目录权限");
    return new IOException("WebDAV 请求失败（HTTP "+status+"）");
  }

  synchronized JSONObject read() throws Exception {
    return read(http, request(), prefs.getString("profile", ""));
  }

  static JSONObject read(OkHttpClient client, Request.Builder builder, String profile) throws Exception {
    Request direct = builder.get().build();
    HttpUrl pilot = pilotFile(direct.url());
    JSONObject result = readFile(client, direct.newBuilder().url(pilot).build(), profile);
    if (!result.getBoolean("exists") && !pilot.equals(direct.url())) {
      JSONObject old = readFile(client, direct, profile);
      if (old.getBoolean("exists")) return old;
    }
    return result;
  }

  private static JSONObject readFile(OkHttpClient client, Request request, String profile) throws Exception {
    JSONObject result = new JSONObject().put("profile", profile);
    try (Response r = client.newCall(request).execute()) {
      if (r.code() == 404 || r.code() == 409) return result.put("exists", false);
      if (r.code() != 200 || r.body() == null) throw failure(r.code());
      if (r.body().source().request(MAX_BYTES + 1L)) throw new IOException("远端收藏文件超过 3 MiB");
      try {
        return result.put("exists", true)
            .put("document", new JSONObject(r.body().string()));
      } catch (org.json.JSONException e) { throw new IOException("远端收藏文件格式无效"); }
    }
  }

  private void checkProfile(JSONObject args) throws Exception {
    if (!args.getString("profile").equals(prefs.getString("profile", "")))
      throw new IOException("连接设置已变更，请重新同步");
  }

  private static HttpUrl journal(HttpUrl direct) {
    HttpUrl file = pilotFile(direct);
    return file.newBuilder().setPathSegment(file.pathSize() - 1, "favorites-v2").addPathSegment("").build();
  }

  private static HttpUrl batchUrl(HttpUrl direct, String device, int number) throws IOException {
    if (!device.matches(DEVICE_ID) || number < 1)
      throw new IOException("收藏同步批次无效");
    return journal(direct).newBuilder().addPathSegment(device).addPathSegment(number + ".json").build();
  }

  synchronized JSONArray devices(JSONObject args) throws Exception {
    checkProfile(args);
    return devices(http, request());
  }

  static JSONArray devices(OkHttpClient client, Request.Builder builder) throws Exception {
    HttpUrl folder = journal(builder.build().url());
    String xml = "<propfind xmlns='DAV:'><prop><resourcetype/></prop></propfind>";
    Request list = builder.url(folder).header("Depth", "1").method("PROPFIND",
        RequestBody.create(xml, MediaType.get("application/xml; charset=utf-8"))).build();
    JSONArray devices = new JSONArray();
    try (Response r = client.newCall(list).execute()) {
      if (r.code() == 404 || r.code() == 409) return devices;
      if (r.code() != 207 || r.body() == null) throw failure(r.code());
      if (r.body().source().request(MAX_BYTES + 1L)) throw new IOException("同步设备列表过大");
      Element root = Jsoup.parse(r.body().string(), "", Parser.xmlParser()).children().first();
      if (root == null || !xmlName(root, "multistatus")) throw new IOException("WebDAV 设备列表格式无效");
      for (Element response : root.children()) {
        if (!xmlName(response, "response")) continue;
        for (Element child : response.children()) {
          if (!xmlName(child, "href")) continue;
          HttpUrl url = folder.resolve(child.text());
          if (url == null || !url.encodedPath().startsWith(folder.encodedPath())) continue;
          String name = url.encodedPath().substring(folder.encodedPath().length()).replaceFirst("/$", "");
          if (name.matches(DEVICE_ID)) devices.put(name);
        }
      }
    }
    return devices;
  }

  private static boolean xmlName(Element element, String name) {
    return element.tagName().equals(name) || element.tagName().endsWith(":" + name);
  }

  synchronized JSONObject batch(JSONObject args) throws Exception {
    checkProfile(args);
    Request.Builder builder = request();
    HttpUrl file = batchUrl(builder.build().url(), args.getString("device"), args.getInt("number"));
    return readFile(http, builder.url(file).get().build(), args.getString("profile"));
  }

  synchronized JSONObject append(JSONObject args) throws Exception {
    checkProfile(args);
    return append(http, request(), args);
  }

  static JSONObject append(OkHttpClient client, Request.Builder builder, JSONObject args) throws Exception {
    HttpUrl direct = builder.build().url();
    HttpUrl file = batchUrl(direct, args.getString("profile"), args.getInt("number"));
    byte[] bytes = args.getJSONObject("document").toString().getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BYTES) throw new IOException("收藏变更批次超过 3 MiB");
    Request put = builder.url(file).header("If-None-Match", "*")
        .put(RequestBody.create(bytes, MediaType.get("application/json; charset=utf-8"))).build();
    try (Response r = client.newCall(put).execute()) {
      if (r.code() != 404 && r.code() != 409) return appendResult(r);
    }
    HttpUrl folder = journal(direct);
    for (HttpUrl dir : new HttpUrl[]{folder.resolve("../"), folder, file.resolve("./")}) {
      Request mkdir = put.newBuilder().url(dir).removeHeader("If-None-Match").method("MKCOL", null).build();
      try (Response r = client.newCall(mkdir).execute()) {
        if (!r.isSuccessful() && r.code() != 405) throw failure(r.code());
      }
    }
    try (Response r = client.newCall(put).execute()) { return appendResult(r); }
  }

  private static JSONObject appendResult(Response r) throws Exception {
    if (r.code() == 412) return new JSONObject().put("conflict", true);
    if (!r.isSuccessful()) throw failure(r.code());
    return new JSONObject().put("conflict", false);
  }
}
