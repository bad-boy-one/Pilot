package org.javpilot.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.*;
import android.webkit.*;
import android.widget.Toast;
import java.io.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
  private static final String ORIGIN = "https://appassets.androidplatform.net";
  private final ThreadPoolExecutor jobs =
      new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24));
  private final ThreadPoolExecutor imageRefresh =
      new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24));
  private final FavoriteImages images = new FavoriteImages();
  private android.widget.FrameLayout root;
  private WebView web;
  private DavFavorites dav;
  private AppProxy proxy;
  private final java.util.concurrent.atomic.AtomicInteger playGeneration =
      new java.util.concurrent.atomic.AtomicInteger();

  static void insets(View v) {
    v.setOnApplyWindowInsetsListener(
        (view, i) -> {
          view.setPadding(
              i.getSystemWindowInsetLeft(),
              i.getSystemWindowInsetTop(),
              i.getSystemWindowInsetRight(),
              i.getSystemWindowInsetBottom());
          return i.consumeSystemWindowInsets();
        });
  }

  @SuppressLint("SetJavaScriptEnabled")
  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    proxy = ((PilotApplication) getApplication()).proxy;
    dav = new DavFavorites(this);
    SharedPreferences prefs = playback();
    SharedPreferences.Editor cleanup = prefs.edit().remove("recent");
    for (String k : prefs.getAll().keySet()) {
      if (k.startsWith("pos:")) cleanup.remove(k);
    }
    cleanup.apply();
    root = new android.widget.FrameLayout(this);
    insets(root);
    web = new WebView(this);
    applyAppearance(getPreferences(MODE_PRIVATE).getString("appearance", "system"));
    root.addView(web);
    setContentView(root);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowContentAccess(false);
    s.setAllowFileAccess(false);
    s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
    web.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return true;
          }

          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (!"https".equals(u.getScheme())) return empty();
            boolean savedImage = FavoriteImages.HOST.equals(u.getAuthority());
            if (savedImage || FavoriteImages.CATALOG_HOST.equals(u.getAuthority())) {
              if (r.isForMainFrame() || !"GET".equals(r.getMethod()) || u.toString().length() > 8192) return empty();
              try {
                File dir = new File(getCacheDir(), savedImage ? PageCacheStorage.IMAGES : PageCacheStorage.COVERS);
                String path = u.getPath();
                FavoriteImages.Loader load;
                if ("/remote".equals(path)) {
                  load = () -> FavoriteImages.download(u.getQueryParameter("url"));
                } else if (path != null && path.startsWith(Av123Artwork.PREFIX)) {
                  load = () -> Av123Artwork.load(path.substring(Av123Artwork.PREFIX.length()), u.getQueryParameter("asset"));
                } else return empty();
                return images.get(dir, u.toString(), load, imageRefresh).response();
              } catch (IOException | RuntimeException e) { return empty(); }
            }
            if (!"appassets.androidplatform.net".equals(u.getAuthority())) return empty();
            String path = u.getPath();
            if (path != null && path.startsWith(Av123Artwork.PREFIX) && !r.isForMainFrame()) {
              try {
                return Av123Artwork.response(path.substring(Av123Artwork.PREFIX.length()), u.getQueryParameter("asset"));
              } catch (IOException | RuntimeException e) { return empty(); }
            }
            if ("/pilot-icon.png".equals(path)) return pilotIcon();
            if (path == null || !path.matches("/(index\\.html|ui\\.js|app\\.js|catalog-cache\\.js|favorites\\.js|settings\\.js|style\\.css)"))
              return empty();
            String type =
                path.endsWith(".js")
                    ? "application/javascript"
                    : path.endsWith(".css")
                        ? "text/css"
                        : "text/html";
            try {
              return new WebResourceResponse(type, "UTF-8", getAssets().open(path.substring(1)));
            } catch (IOException e) {
              return empty();
            }
          }
        });
    web.addJavascriptInterface(new Bridge(), "Pilot");
    web.loadUrl(ORIGIN + "/index.html");
    if (android.os.Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher()
          .registerOnBackInvokedCallback(
              android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
  }

  // The launcher and WebView share the same binary PNG. This drawable has no XML variants.
  @SuppressLint("ResourceType")
  private WebResourceResponse pilotIcon() {
    return new WebResourceResponse("image/png", null, getResources().openRawResource(R.drawable.pilot_artwork));
  }

  private WebResourceResponse empty() {
    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
  }

  static String documentName(Context c, Uri uri) {
    try (Cursor cursor =
        c.getContentResolver()
            .query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null)
        return cursor.getString(0);
    } catch (RuntimeException ignored) {
    }
    return "本地视频";
  }

  private SharedPreferences playback() {
    return getSharedPreferences("playback", MODE_PRIVATE);
  }

  private void deliver(int id, Object result, String error) {
    String payload = JSONObject.quote(String.valueOf(result));
    String script =
        "window.receive && window.receive("
            + id
            + ","
            + payload
            + ","
            + JSONObject.quote(error)
            + ")";
    runOnUiThread(
        () -> {
          if (web != null && !isFinishing()) web.evaluateJavascript(script, null);
        });
  }

  private static JSONObject entry(JSONObject raw) throws JSONException {
    JSONObject out = new JSONObject();
    for (String k : new String[] {"source", "url", "title", "code", "cover"}) {
      String value = raw.optString(k);
      out.put(k, value.substring(0, Math.min(value.length(), 2048)));
    }
    return out;
  }

  private void launch(JSONObject row, String media, String referer) {
    Intent i =
        new Intent(this, PlayerActivity.class)
            .putExtra("source", row.optString("source"))
            .putExtra("referer", referer)
            .putExtra("title", row.optString("title", row.optString("code")))
            .putExtra("media", media);
    runOnUiThread(
        () -> {
          if (!isFinishing() && web != null) startActivity(i);
        });
  }

  private boolean systemDark() {
    return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
        == Configuration.UI_MODE_NIGHT_YES;
  }

  private void applyAppearance(String mode) {
    boolean dark = "dark".equals(mode) || ("system".equals(mode) && systemDark());
    int canvas = dark ? 0xff101012 : 0xfff7f7f7;
    root.setBackgroundColor(canvas);
    web.setBackgroundColor(canvas);
    getWindow().setStatusBarColor(canvas);
    getWindow().setNavigationBarColor(canvas);
    View decor = getWindow().getDecorView();
    int lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    int flags = decor.getSystemUiVisibility();
    decor.setSystemUiVisibility(dark ? flags & ~lightBars : flags | lightBars);
  }

  @Override public void onConfigurationChanged(Configuration config) {
    super.onConfigurationChanged(config);
    web.evaluateJavascript("typeof applyTheme === 'function' && applyTheme()", null);
  }

  private class Bridge {
    @JavascriptInterface public boolean isSystemDark() { return systemDark(); }

    @JavascriptInterface public void setAppearance(String mode) {
      if (!"light".equals(mode) && !"dark".equals(mode) && !"system".equals(mode)) return;
      runOnUiThread(() -> {
        if (web == null || isFinishing()) return;
        getPreferences(MODE_PRIVATE).edit().putString("appearance", mode).apply();
        applyAppearance(mode);
      });
    }

    @JavascriptInterface
    public void request(int id, String method, String payload) {
      if (payload == null || payload.length() > ("davAppend".equals(method) ? DavFavorites.MAX_BYTES + 8192 : 16000)) {
        deliver(id, "", "参数过长");
        return;
      }
      if ("cancelPlay".equals(method)) {
        playGeneration.incrementAndGet();
        deliver(id, true, "");
        return;
      }
      final int generation = "play".equals(method) ? playGeneration.incrementAndGet() : -1;
      try {
        jobs.execute(
            () -> {
              try {
                JSONObject args = new JSONObject(payload);
                Object result;
                switch (method) {
                  case "proxySettings": case "proxyRefresh": case "proxyTest":
                  case "proxyApply": case "proxyClear":
                    result = proxy.request(method, args);
                    break;
                  case "cacheUsage": result = PageCacheStorage.usage(getCacheDir()); break;
                  case "clearCache":
                    String category = args.optString("category");
                    PageCacheStorage.clear(getCacheDir(), category);
                    if (category.isEmpty()) runOnUiThread(() -> { if (web != null) web.clearCache(true); });
                    result = PageCacheStorage.usage(getCacheDir());
                    break;
                  case "davSettings": result = dav.settings(); break;
                  case "davSave": result = dav.save(args); break;
                  case "davSubscription": result = dav.subscription(args, proxy); break;
                  case "davRead": result = dav.read(); break;
                  case "davDevices": result = dav.devices(args); break;
                  case "davBatch": result = dav.batch(args); break;
                  case "davAppend": result = dav.append(args); break;
                  case "list":
                    Site siteId = Site.byId(args.getString("source"));
                    String period = args.optString("period");
                    int page = args.optInt("page", 1);
                    if (args.has("actress")) {
                      String url = Actresses.pageUrl(siteId, args.getString("actress"), page);
                      var doc = Catalog.page(siteId, url);
                      result = Catalog.parseListing(siteId, doc, page)
                          .put("avatar", Actresses.avatar(siteId, doc));
                      break;
                    }
                    result = period.isEmpty() ? Catalog.listing(siteId, args.optString("q"), page, "")
                        : RankingCache.get(new File(getCacheDir(), PageCacheStorage.RANKINGS), siteId, period, page,
                            java.time.LocalDate.now(), () -> Catalog.listing(siteId, "", page, period));
                    break;
                  case "detail":
                    result =
                        Catalog.detail(Site.byId(args.getString("source")), args.getString("url"));
                    break;
                  case "play":
                    {
                      JSONObject row = entry(args);
                      String url = row.getString("url");
                      Streams.Source stream = Streams.resolve(Site.byId(row.getString("source")), url);
                      if (generation == playGeneration.get()) launch(row, stream.url(), stream.referer());
                      result = true;
                      break;
                    }
                  case "open":
                    {
                      Site site = Site.byId(args.getString("source"));
                      String url = args.getString("url");
                      if (!site.accepts(url)) throw new IOException("站点地址无效");
                      runOnUiThread(() -> openBrowser(url));
                      result = true;
                      break;
                    }
                  case "openList":
                    {
                      Site site = Site.byId(args.getString("source"));
                      String url = args.has("actress")
                          ? Actresses.pageUrl(site, args.getString("actress"), args.optInt("page", 1))
                          : site.listUrl(
                              args.optString("q"),
                              args.optInt("page", 1),
                              args.optString("period"));
                      runOnUiThread(() -> openBrowser(site.studioRanking() ? site.root() : url));
                      result = true;
                      break;
                    }
                  default:
                    throw new IOException("不支持的操作");
                }
                deliver(id, result, "");
              } catch (Exception e) {
                String message = e.getMessage();
                if (e instanceof java.net.UnknownHostException) {
                  if (message == null || !(message.startsWith("系统 DNS") || message.contains("只返回了受限地址")))
                    message = "系统无法解析站点或代理主机";
                  message += "。" + networkHint();
                }
                else if (e instanceof java.io.InterruptedIOException) message = "站点请求超时";
                else if (!(e instanceof IOException) || message == null || message.length() > 100)
                  message = "无法读取站点数据";
                deliver(id, "", message);
              }
            });
      } catch (RejectedExecutionException e) {
        deliver(id, "", "请求过多，请稍后重试");
      }
    }
  }

  private void openBrowser(String url) {
    try {
      startActivity(
          new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
    } catch (android.content.ActivityNotFoundException | SecurityException e) {
      Toast.makeText(this, "找不到浏览器", Toast.LENGTH_SHORT).show();
    }
  }

  private String networkHint() {
    if (proxy.enabled()) return "请在应用内代理设置中测试或切换节点";
    android.net.ConnectivityManager manager = getSystemService(android.net.ConnectivityManager.class);
    android.net.Network active = manager.getActiveNetwork();
    if (active == null) return "当前应用没有可用的网络连接";
    android.net.NetworkCapabilities caps = manager.getNetworkCapabilities(active);
    if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))
      return "当前应用使用 VPN，请检查代理日志中的域名规则和 DNS 上游";
    if (manager.getDefaultProxy() != null) return "当前已配置系统代理，请检查代理主机与端口";
    return "可在设置中配置应用内代理，或检查当前网络";
  }

  @Override
  public void onBackPressed() {
    web.evaluateJavascript(
        "typeof backPage === 'function' && backPage()",
        v -> {
          if (!"true".equals(v)) finish();
        });
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (web != null) web.evaluateJavascript("window.resumed && window.resumed()", null);
  }

  @Override
  protected void onDestroy() {
    jobs.shutdownNow();
    imageRefresh.shutdownNow();
    if (web != null) {
      web.removeJavascriptInterface("Pilot");
      web.destroy();
      web = null;
    }
    super.onDestroy();
  }
}
