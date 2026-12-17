package org.javpilot.mobile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.Proxy;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ProxySubscription {
  private static final int MAX_BYTES = 1024 * 1024;
  private static final int MAX_NODES = 256;
  private static final Pattern INFO = Pattern.compile(
      "流量|到期|重置|官网|有效期|剩余|过期|過期|剩餘|重設|官網|traffic|expir|reset", Pattern.CASE_INSENSITIVE);
  // Subscription refresh must work before a node is available, even if the old node is down.
  private static final OkHttpClient DIRECT = new OkHttpClient.Builder()
      .proxy(Proxy.NO_PROXY).dns(host -> Network.resolve(Dns.SYSTEM, host))
      .followRedirects(false).followSslRedirects(false)
      .callTimeout(25, TimeUnit.SECONDS).build();

  static JSONArray fetch(String url) throws IOException {
    return fetch(DIRECT, url);
  }

  static HttpUrl validateUrl(String url) throws IOException {
    HttpUrl source = url == null || url.length() > 8192 ? null : HttpUrl.parse(url.trim());
    if (source == null || !source.isHttps() || !source.username().isEmpty()
        || !source.password().isEmpty() || source.fragment() != null)
      throw new IOException("请输入完整的 HTTPS 订阅链接");
    // OkHttp bypasses custom DNS for literal IPs. Apply the same checks here.
    if (source.host().contains(":") || source.host().matches("[0-9.]+")) {
      try {
        Network.resolve(Dns.SYSTEM, source.host());
      } catch (IOException ignored) {
        throw new IOException("请使用公网 HTTPS 订阅地址");
      }
    }
    return source;
  }

  static JSONArray fetch(OkHttpClient client, String url) throws IOException {
    Request request = new Request.Builder().url(validateUrl(url)).header("User-Agent", "v2rayNG/1.9.0").build();
    int status;
    String data = null;
    try (Response response = client.newCall(request).execute()) {
      status = response.code();
      ResponseBody body = response.body();
      if (response.isSuccessful() && body != null && !body.source().request(MAX_BYTES + 1L))
        data = body.source().readUtf8();
    } catch (IOException | RuntimeException ignored) {
      // HTTP and TLS exceptions may contain the subscription URL.
      throw new IOException("订阅下载失败，请检查链接和网络");
    }
    if (status >= 300 && status < 400) throw new IOException("订阅地址发生跳转，请填写最终的 HTTPS 链接");
    if (status < 200 || status >= 300) throw new IOException("订阅下载失败（HTTP " + status + "）");
    if (data == null) throw new IOException("订阅内容为空或超过 1 MiB");
    return parse(data);
  }

  static JSONArray parse(String body) throws IOException {
    if (body == null || body.length() > MAX_BYTES) throw new IOException("订阅内容无效或过大");
    String text = body.replace("\uFEFF", "").trim();
    if (!text.startsWith("{") && !text.contains("://")) {
      try {
        String encoded = text.replaceAll("\\s+", "").replace('-', '+').replace('_', '/');
        text = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8).trim();
      } catch (IllegalArgumentException ignored) {
        throw new IOException("无法识别订阅格式，请使用通用订阅链接");
      }
    }
    JSONArray nodes = new JSONArray();
    Set<String> seen = new HashSet<>();
    if (text.startsWith("{")) {
      JSONArray outbounds;
      try {
        outbounds = new JSONObject(text).getJSONArray("outbounds");
      } catch (JSONException | StackOverflowError ignored) {
        throw new IOException("无法读取订阅中的节点列表");
      }
      for (int i = 0; i < outbounds.length() && nodes.length() < MAX_NODES; i++) {
        try {
          JSONObject item = outbounds.getJSONObject(i);
          JSONObject tls = item.getJSONObject("tls");
          if (!tls.getBoolean("enabled") || !verified(tls.optString("insecure", "false"))) continue;
          JSONObject obfs = item.optJSONObject("obfs");
          add(nodes, seen, item.getString("type"), item.optString("tag"), item.getString("server"),
              item.getInt("server_port"), item.getString("password"), tls.optString("server_name"),
              tls.optJSONArray("alpn"), obfs == null ? "" : obfs.getString("type"),
              obfs == null ? "" : obfs.getString("password"));
        } catch (JSONException | IllegalArgumentException ignored) { /* Skip unrelated outbounds. */ }
      }
    } else {
      BufferedReader lines = new BufferedReader(new StringReader(text));
      for (String line; nodes.length() < MAX_NODES && (line = lines.readLine()) != null; ) {
        if (line.length() > 4096 || !line.contains("://")) continue;
        try {
          // Parse the label separately. Providers often leave spaces and '|' unescaped.
          int hash = line.indexOf('#');
          URI uri = URI.create((hash < 0 ? line : line.substring(0, hash)).trim());
          String name = hash < 0 ? "" : URLDecoder.decode(line.substring(hash + 1), "UTF-8");
          Map<String, String> params = query(uri.getRawQuery());
          JSONArray alpn = null;
          if (params.containsKey("alpn")) {
            alpn = new JSONArray();
            for (String protocol : params.get("alpn").split(",")) alpn.put(protocol);
          }
          add(nodes, seen, uri.getScheme(), name, uri.getHost(), uri.getPort(),
              uri.getUserInfo(), params.get("sni"), alpn, params.getOrDefault("obfs", ""),
              params.getOrDefault("obfs-password", ""));
        } catch (JSONException | IllegalArgumentException ignored) { /* Ignore malformed lines. */ }
      }
    }
    if (nodes.length() == 0) throw new IOException("未找到可用的 AnyTLS 或 Hysteria2 节点");
    return nodes;
  }

  private static boolean verified(String insecure) {
    return "0".equals(insecure) || "false".equalsIgnoreCase(insecure);
  }

  private static Map<String, String> query(String raw) throws IOException {
    Map<String, String> values = new HashMap<>();
    if (raw == null) return values;
    for (String pair : raw.split("&")) {
      int index = pair.indexOf('=');
      String key = URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), "UTF-8")
          .toLowerCase(Locale.ROOT);
      // '+' is a valid character in a URI password, unlike in an HTML form.
      String value = index < 0 ? "" : URLDecoder.decode(pair.substring(index + 1).replace("+", "%2B"), "UTF-8");
      if (key.matches("insecure|allowinsecure|skip-cert-verify") && !verified(value))
        throw new IllegalArgumentException();
      values.put(key, value);
    }
    return values;
  }

  private static String host(String value) {
    if (value == null || value.length() > 253) throw new IllegalArgumentException();
    String host = new HttpUrl.Builder().scheme("https").host(value).build().host();
    if (!host.contains(":")) {
      for (String label : host.split("\\.", -1))
        if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) throw new IllegalArgumentException();
    }
    return host;
  }

  private static void add(JSONArray nodes, Set<String> seen, String type, String name, String server,
      int port, String password, String sni, JSONArray alpn, String obfs, String obfsPassword)
      throws JSONException {
    if ("hy2".equals(type)) type = "hysteria2";
    if (!"anytls".equals(type) && !"hysteria2".equals(type)) return;
    if (port < 1 || port > 65535 || password == null || password.isEmpty() || password.length() > 1024) return;
    name = name == null ? "" : name.trim();
    if (INFO.matcher(name).find() || name.length() > 128 || name.contains("://")) return;
    server = host(server);
    JSONObject node = new JSONObject().put("type", type).put("server", server).put("port", port)
        .put("sni", sni == null || sni.isEmpty() ? server : host(sni)).put("password", password);
    if (!obfs.isEmpty()) {
      if (!"hysteria2".equals(type) || !"salamander".equals(obfs) || obfsPassword.length() > 1024
          || obfsPassword.getBytes(StandardCharsets.UTF_8).length < 4) return;
      node.put("obfs", obfs).put("obfsPassword", obfsPassword);
    }
    if (alpn != null && alpn.length() > 0) {
      if (alpn.length() > 8) return;
      for (int i = 0; i < alpn.length(); i++) {
        if (!alpn.getString(i).matches("[!-~]{1,255}")) return;
      }
      node.put("alpn", alpn);
    }
    if (seen.add(node.toString()))
      nodes.put(node.put("name", name.isEmpty() ? type + " " + (nodes.length() + 1) : name));
  }
}
