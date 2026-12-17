package org.javpilot.mobile;

import static org.junit.Assert.*;
import java.net.*;
import java.util.*;
import org.junit.Test;

public class NetworkTest {
  @Test public void queuedRequestsCannotOutliveTheirRoute() {
    Network.Route original = Network.route;
    try {
      String host = "media.invalid";
      var item = new okhttp3.Request.Builder().url("https://" + host + "/test").build();
      okhttp3.Call.Factory chunks = Network.streamCalls(host, host::equals);
      var queued = chunks.newCall(item);
      Network.route = () -> { throw new java.io.IOException("relay unavailable"); };
      Network.routeChanged();
      assertTrue(assertThrows(java.io.IOException.class, queued::execute).getMessage().contains("代理设置已更新"));
      assertEquals("relay unavailable", assertThrows(java.io.IOException.class,
          () -> chunks.newCall(item).execute()).getMessage());
      assertEquals("relay unavailable", assertThrows(java.io.IOException.class,
          () -> Network.fetch(item.url().toString(), host, "")).getMessage());
    } finally {
      Network.route = original;
      Network.routeChanged();
    }
  }

  @Test public void requireExplicitChallengeSignalForForbiddenLists() throws Exception {
    okhttp3.Response.Builder response = new okhttp3.Response.Builder()
        .request(new okhttp3.Request.Builder().url(Site.AV123.listUrl("", 1, "")).build())
        .protocol(okhttp3.Protocol.HTTP_1_1).message("Forbidden").code(403);
    java.io.IOException denied = assertThrows(java.io.IOException.class, () -> Network.checkStatus(response.build()));
    assertTrue(denied.getMessage().contains("具体原因未确认"));
    response.header("cf-mitigated", "challenge");
    assertTrue(assertThrows(java.io.IOException.class, () -> Network.checkStatus(response.build()))
        .getMessage().contains("123av.com 暂时无法访问"));
    Network.checkStatus(response.removeHeader("cf-mitigated").code(200).build());
  }
  @Test public void mixedAnswersKeepUsableRoutes() throws Exception {
    InetAddress local = InetAddress.getByName("192.168.10.1");
    InetAddress publicIp = InetAddress.getByName("192.0.2.20");
    assertEquals(Collections.singletonList(publicIp),
        Network.resolve(h -> Arrays.asList(local, publicIp), "catalog.example"));
  }

  @Test public void distinguishRestrictedFromUnresolved() throws Exception {
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    assertTrue(assertThrows(UnknownHostException.class,
        () -> Network.resolve(h -> Collections.singletonList(loopback), "catalog.example"))
        .getMessage().contains("受限地址"));
    assertTrue(assertThrows(UnknownHostException.class,
        () -> Network.resolve(h -> {throw new UnknownHostException(h);}, "catalog.example"))
        .getMessage().contains("系统 DNS 未能解析 catalog.example"));
  }

  @Test public void recognizeOnlySelectedProxyHost() {
    List<Proxy> proxies = Arrays.asList(Proxy.NO_PROXY, new Proxy(Proxy.Type.HTTP,
        InetSocketAddress.createUnresolved("proxy.lan", 8080)));
    assertTrue(Network.isHttpProxyHost(proxies, "proxy.lan"));
    assertFalse(Network.isHttpProxyHost(proxies, "other.lan"));
  }
}
