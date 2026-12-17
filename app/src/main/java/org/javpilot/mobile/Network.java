package org.javpilot.mobile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

final class Network {
  interface Route { ProxyRelay current() throws IOException; }
  static volatile Route route = () -> null;
  private static volatile long revision;
  static final String UA =
      "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile"
          + " Safari/537.36";
  private static final OkHttpClient BASE =
      new OkHttpClient.Builder()
          .connectTimeout(12, TimeUnit.SECONDS)
          .readTimeout(20, TimeUnit.SECONDS)
          .build();

  static List<InetAddress> resolve(Dns dns, String host) throws UnknownHostException {
    List<InetAddress> answers;
    try {
      answers = dns.lookup(host);
    } catch (UnknownHostException e) {
      UnknownHostException failure = new UnknownHostException("系统 DNS 未能解析 " + host);
      failure.initCause(e);
      throw failure;
    }
    List<InetAddress> usable = new ArrayList<>();
    for (InetAddress ip : answers) {
      byte[] bytes = ip.getAddress();
      if (!ip.isAnyLocalAddress() && !ip.isLoopbackAddress() && !ip.isLinkLocalAddress()
          && !ip.isSiteLocalAddress() && !ip.isMulticastAddress()
          && !(bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc)) usable.add(ip);
    }
    if (usable.isEmpty()) {
      throw new UnknownHostException(answers.isEmpty() ? "系统 DNS 没有返回 " + host + " 的地址"
          : host + " 只返回了受限地址，请检查代理的 DNS 映射");
    }
    return usable;
  }

  static boolean isHttpProxyHost(List<Proxy> proxies, String host) {
    for (Proxy proxy : proxies) {
      if (proxy.type() == Proxy.Type.HTTP && proxy.address() instanceof InetSocketAddress
          && host.equalsIgnoreCase(((InetSocketAddress) proxy.address()).getHostString())) return true;
    }
    return false;
  }

  static OkHttpClient client(String initialHost, Predicate<String> hosts) {
    long expected = revision;
    try {
      return client(initialHost, hosts, route.current(), expected);
    } catch (IOException unavailable) {
      return blocked(unavailable);
    }
  }

  // No fallback to the system network on keystore or relay failure.
  private static OkHttpClient blocked(IOException failure) {
    return BASE.newBuilder().addInterceptor(chain -> { throw failure; }).build();
  }

  // Media3 creates the factory on the UI thread. Resolve the route on a loader thread
  // and keep one client (and its pooled TLS connections) for consecutive HLS chunks.
  static Call.Factory streamCalls(String host, Predicate<String> hosts) {
    return new Call.Factory() {
      private long version;
      private ProxyRelay relay;
      private OkHttpClient client;

      @Override public synchronized Call newCall(Request request) {
        long expected = revision;
        try {
          ProxyRelay active = route.current();
          if (client == null || version != expected || active != relay) {
            version = expected;
            relay = active;
            client = Network.client(host, hosts, relay, expected);
          }
          return client.newCall(request);
        } catch (IOException unavailable) {
          return blocked(unavailable).newCall(request);
        }
      }
    };
  }

  private static void checkTarget(HttpUrl url, Predicate<String> hosts) throws IOException {
    if (!url.isHttps() || url.port() != 443 || !url.username().isEmpty()
        || !url.password().isEmpty() || !hosts.test(url.host()))
      throw new IOException("站点返回了不受支持的地址");
  }

  static OkHttpClient client(String initialHost, Predicate<String> hosts, ProxyRelay relay) {
    return client(initialHost, hosts, relay, revision);
  }

  private static OkHttpClient client(String initialHost, Predicate<String> hosts, ProxyRelay relay,
      long expected) {
    OkHttpClient.Builder builder = BASE.newBuilder().addInterceptor(chain -> {
      // An old request can still be queued when the user enables the proxy.
      if (expected != revision) throw new IOException("代理设置已更新，请重试");
      checkTarget(chain.request().url(), hosts);
      return chain.proceed(chain.request());
    });
    if (relay != null) {
      builder.proxy(relay.endpoint)
          .dns(host -> {
            if (!"127.0.0.1".equals(host)) throw new UnknownHostException("代理地址无效");
            return Dns.SYSTEM.lookup(host);
          })
          .proxyAuthenticator((route, response) -> {
            Request tunnel = response.request();
            if (!"CONNECT".equals(tunnel.method()) || tunnel.header("Proxy-Authorization") != null)
              return null;
            checkTarget(tunnel.url(), hosts);
            return tunnel.newBuilder().header("Proxy-Authorization", relay.authorization).build();
          })
          .addInterceptor(chain -> {
            if (!relay.alive()) throw new IOException("应用内代理已停止，请重试");
            return chain.proceed(chain.request());
          });
    } else {
      // OkHttp also resolves the system-selected HTTP proxy here. That endpoint may be on the LAN.
      builder.dns(host -> {
        if (!hosts.test(host) && isHttpProxyHost(
            BASE.proxySelector().select(URI.create("https://" + initialHost)), host))
          return Dns.SYSTEM.lookup(host);
        return resolve(Dns.SYSTEM, host);
      });
    }
    return builder
        .addNetworkInterceptor(
            chain -> {
              checkTarget(chain.request().url(), hosts);
              return chain.proceed(chain.request());
            })
        .build();
  }

  static void routeChanged() {
    revision++;
    BASE.dispatcher().cancelAll();
    BASE.connectionPool().evictAll();
  }

  static void checkStatus(Response response) throws IOException {
    int code = response.code();
    String host = response.request().url().host();
    if ("challenge".equalsIgnoreCase(response.header("cf-mitigated")))
      throw new IOException(host + " 暂时无法访问（HTTP " + code + "）");
    if (code == 403) throw new IOException(host + " 拒绝了此请求（HTTP 403），具体原因未确认");
    if (!response.isSuccessful()) throw new IOException("站点返回 HTTP " + code);
  }

  static String fetch(String url, String host, String referer) throws IOException {
    Request.Builder builder =
        new Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
    if (!referer.isEmpty()) builder.header("Referer", referer);
    try (Response response =
        client(host, host::equals)
            .newBuilder()
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
            .newCall(builder.build())
            .execute()) {
      checkStatus(response);
      if (response.body() == null) throw new IOException("站点响应没有内容");
      try (InputStream in = response.body().byteStream();
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) {
          if (out.size() + n > 4 * 1024 * 1024) throw new IOException("站点响应过大");
          out.write(buffer, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8.name());
      }
    }
  }
}
