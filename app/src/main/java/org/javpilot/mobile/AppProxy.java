package org.javpilot.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One route for content requests, independent of WebDAV and subscription downloads. */
final class AppProxy {
  interface Subscription { JSONArray fetch(String url) throws IOException; }
  private static final String KEY = "javpilot.proxy.v1";
  private static final String UNREADABLE = "无法读取已保存的订阅，请重新导入或删除订阅";
  private final SharedPreferences prefs;
  private final File program;
  private final Subscription subscription;
  private final Object edits = new Object();
  private ProxyRelay running;

  AppProxy(Context context) {
    this(context, context.getSharedPreferences("app_proxy", Context.MODE_PRIVATE), ProxySubscription::fetch);
  }

  AppProxy(Context context, SharedPreferences prefs, Subscription subscription) {
    this.prefs = prefs;
    this.subscription = subscription;
    program = new File(context.getApplicationInfo().nativeLibraryDir, "libpilotproxy.so");
  }

  boolean enabled() { return prefs.getBoolean("enabled", false); }

  private JSONObject read() throws IOException {
    try {
      return new JSONObject(LocalSecrets.read(prefs, KEY));
    } catch (Exception ignored) {
      throw new IOException(UNREADABLE);
    }
  }

  private static JSONObject node(JSONObject config, int index) throws IOException {
    JSONArray nodes = config.optJSONArray("nodes");
    JSONObject node = nodes == null ? null : nodes.optJSONObject(index);
    if (node == null) throw new IOException("请先导入订阅并选择节点");
    return node;
  }

  // Created lazily on the first worker request, including a restored player process.
  synchronized ProxyRelay current() throws IOException {
    if (!enabled()) return null;
    if (running == null || !running.alive())
      running = ProxyRelay.start(program, node(read(), prefs.getInt("selected", 0)));
    return running;
  }

  private static JSONArray labels(JSONArray nodes) throws JSONException {
    JSONArray labels = new JSONArray();
    for (int i = 0; i < nodes.length(); i++) {
      JSONObject n = nodes.getJSONObject(i);
      labels.put(new JSONObject().put("name", n.getString("name"))
          .put("type", "anytls".equals(n.getString("type")) ? "AnyTLS" : "Hysteria2"));
    }
    return labels;
  }

  private JSONObject settings() throws JSONException {
    boolean configured = prefs.contains("secret");
    JSONObject state = new JSONObject().put("configured", configured).put("enabled", enabled())
        .put("hasLink", false).put("needsRefresh", false)
        .put("nodes", new JSONArray()).put("selected", prefs.getInt("selected", 0))
        .put("updated", 0).put("error", "");
    if (configured || enabled()) {
      try {
        JSONObject config = read();
        state.put("hasLink", !config.getString("url").isEmpty())
            .put("needsRefresh", config.optBoolean("needsRefresh"));
        state.put("nodes", labels(config.getJSONArray("nodes"))).put("updated", config.getLong("updated"));
        if (enabled()) current();
      } catch (IOException failure) {
        state.put("error", failure.getMessage());
      } catch (JSONException invalid) {
        state.put("error", UNREADABLE);
      }
    }
    return state;
  }

  private static int findSelection(JSONObject previous, JSONArray nodes) throws JSONException {
    for (int i = 0; i < nodes.length(); i++) {
      JSONObject next = nodes.getJSONObject(i);
      if (previous.getString("type").equals(next.getString("type"))
          && previous.getString("name").equals(next.getString("name"))) return i;
    }
    return -1;
  }

  private long linkChanged(JSONObject config) {
    // Older installs only recorded the time of the last successful download.
    return prefs.getLong("linkChanged", config == null ? 0 : config.optLong("updated"));
  }

  private static long nextChange(long previous) {
    return Math.max(System.currentTimeMillis(), previous + 1);
  }

  private static void encrypt(SharedPreferences.Editor edit, JSONObject config) throws IOException {
    try {
      LocalSecrets.write(edit, KEY, config.toString());
    } catch (Exception ignored) {
      throw new IOException("无法加密订阅，原设置已保留");
    }
  }

  // Merge only the URL. No network access, relay restart or node switch on a remote change.
  DavSubscription.Link mergeLink(DavSubscription.Link remote) throws Exception {
    synchronized (edits) {
      JSONObject config = prefs.contains("secret") ? read() : null;
      DavSubscription.Link local = new DavSubscription.Link(
          config == null ? "" : config.getString("url"), linkChanged(config));
      if (remote.compareTo(local) <= 0) return local;
      SharedPreferences.Editor edit = prefs.edit().putLong("linkChanged", remote.changed());
      if (config == null && !remote.url().isEmpty()) {
        config = new JSONObject().put("nodes", new JSONArray()).put("updated", 0);
      }
      if (config != null && !remote.url().equals(local.url())) {
        if (remote.url().isEmpty() && config.getJSONArray("nodes").length() == 0) {
          edit.remove("secret").remove("iv");
        } else {
          encrypt(edit, config.put("url", remote.url()).put("needsRefresh", !remote.url().isEmpty()));
        }
      }
      commit(edit);
      return remote;
    }
  }

  private void refresh(String url) throws Exception {
    // Keep the selected route when refreshing or rotating an active subscription token.
    JSONObject old = url.isEmpty() || enabled() ? read() : null;
    boolean replace = !url.isEmpty();
    if (!replace) url = old.getString("url");
    if (url.isEmpty()) throw new IOException("请填写 HTTPS 订阅链接");
    JSONArray nodes = subscription.fetch(url);
    int selected = old != null && old.getJSONArray("nodes").length() > 0
        ? findSelection(node(old, prefs.getInt("selected", 0)), nodes) : 0;
    if (selected < 0 && enabled()) throw new IOException("订阅中未找到当前节点，请先停用代理再更新订阅");
    selected = Math.max(0, selected);
    JSONObject config = new JSONObject().put("url", url).put("nodes", nodes)
        .put("updated", System.currentTimeMillis());
    long changed = linkChanged(old);
    SharedPreferences.Editor edit = prefs.edit().putLong("linkChanged", replace ? nextChange(changed) : changed);
    encrypt(edit, config);
    change(edit, enabled(), selected, config);
  }

  private void commit(SharedPreferences.Editor edit) throws IOException {
    boolean wasEnabled = enabled(), hadChange = prefs.contains("linkChanged");
    long changed = prefs.getLong("linkChanged", 0);
    int oldSelection = prefs.getInt("selected", 0);
    String iv = prefs.getString("iv", null), secret = prefs.getString("secret", null);
    if (!edit.commit()) {
      // commit() changes memory before writing to disk. Restore the previous route
      // even on a failed disable/delete, so subsequent calls cannot leak directly.
      SharedPreferences.Editor previous = prefs.edit();
      if (hadChange) previous.putLong("linkChanged", changed);
      else previous.remove("linkChanged");
      previous.putBoolean("enabled", wasEnabled).putInt("selected", oldSelection)
          .putString("iv", iv).putString("secret", secret).apply();
      throw new IOException("代理设置保存失败，请检查存储空间");
    }
  }

  private synchronized void change(SharedPreferences.Editor edit, boolean enable, int selected,
      JSONObject config) throws IOException {
    boolean wasEnabled = enabled();
    ProxyRelay next = enable ? ProxyRelay.start(program, node(config, selected)) : null;
    try {
      commit(edit.putBoolean("enabled", enable).putInt("selected", selected));
    } catch (IOException failure) {
      if (next != null) next.close();
      throw failure;
    }
    if (running != null) running.close();
    running = next;
    if (wasEnabled || enable) Network.routeChanged();
  }

  private JSONObject test(int selected) throws Exception {
    try (ProxyRelay test = ProxyRelay.start(program, node(read(), selected))) {
      String host = "www.gstatic.com";
      OkHttpClient http = Network.client(host, host::equals, test).newBuilder()
          .followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build();
      long start = System.nanoTime();
      Request request = new Request.Builder().url("https://" + host + "/generate_204").build();
      try (Response response = http.newCall(request).execute()) {
        if (response.code() != 204) throw new IOException();
        return new JSONObject().put("ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
      } catch (IOException ignored) {
        throw new IOException("节点测试失败，请检查网络或更换节点");
      }
    }
  }

  JSONObject request(String method, JSONObject args) throws Exception {
    // Serialize edits without stopping content requests during a download or a test.
    synchronized (edits) {
      switch (method) {
        case "proxySettings": break;
        case "proxyRefresh": refresh(args.optString("url").trim()); break;
        case "proxyTest": return test(args.getInt("selected"));
        case "proxyApply":
          boolean enable = args.getBoolean("enabled");
          int index = enable ? args.getInt("selected") : prefs.getInt("selected", 0);
          change(prefs.edit(), enable, index, enable ? read() : null);
          break;
        case "proxyClear":
          change(prefs.edit().clear().putLong("linkChanged", nextChange(linkChanged(null))), false, 0, null);
          break;
        default: throw new IOException("不支持的代理操作");
      }
      return settings();
    }
  }
}
