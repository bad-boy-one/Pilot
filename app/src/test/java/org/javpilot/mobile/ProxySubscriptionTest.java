package org.javpilot.mobile;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import okhttp3.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ProxySubscriptionTest {
  private static final String NODE = "anytls://a+b%3Ac%40d@node.example:8443?"
      + "insecure=0&sni=tls.example&alpn=h2%2Chttp%2F1.1#%E9%A6%99%E6%B8%AF%201";

  @Test public void readsUriListsAndBothBase64Alphabets() throws Exception {
    String list = "vless://unsupported@skip.example:443\r\n" + NODE + "\r\n"
        + "hysteria2://pass@hy.example:443?sni=tls.example&obfs=salamander&obfs-password=x+y%3Dz#日本 2";
    byte[] bytes = list.getBytes(StandardCharsets.UTF_8);
    for (String data : new String[] {list, Base64.getEncoder().encodeToString(bytes),
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
        Base64.getMimeEncoder().encodeToString(bytes)}) {
      JSONArray nodes = ProxySubscription.parse(data);
      assertEquals(2, nodes.length());
      JSONObject first = nodes.getJSONObject(0), second = nodes.getJSONObject(1);
      assertEquals("香港 1", first.getString("name"));
      assertEquals("a+b:c@d", first.getString("password"));
      assertEquals("node.example", first.getString("server"));
      assertEquals(8443, first.getInt("port"));
      assertEquals("tls.example", first.getString("sni"));
      assertEquals("http/1.1", first.getJSONArray("alpn").getString(1));
      assertEquals("日本 2", second.getString("name"));
      assertEquals("hysteria2", second.getString("type"));
      assertEquals("salamander", second.getString("obfs"));
      assertEquals("x+y=z", second.getString("obfsPassword"));
    }
  }

  @Test public void skipsMetadataDuplicatesAndUnsupportedOptions() throws Exception {
    JSONArray nodes = ProxySubscription.parse(String.join("\n",
        "anytls://ad@node.example:22#剩余流量 10 GB",
        "anytls://ad@node.example:23#套餐到期时间",
        "anytls://p@bad.example:65536", "anytls://missing.example:443",
        "hy2://p@bad.example:443?obfs=salamander&obfs-password=123",
        "hy2://p@bad.example:443?obfs=invalid&obfs-password=abcd",
        "anytls://p@bad.example:443?insecure=1&insecure=0",
        "anytls://p@bad.example:443?allowInsecure=true",
        "anytls://p@bad.example:443?skip-cert-verify",
        "anytls://p@bad.example:443?alpn=%ZZ", NODE, NODE + "-alias",
        "hy2://pass@[2001:db8::1]:9443#IPv6 | 1"));
    assertEquals(2, nodes.length());
    assertEquals("香港 1", nodes.getJSONObject(0).getString("name"));
    assertEquals("2001:db8::1", nodes.getJSONObject(1).getString("sni"));
    assertEquals("IPv6 | 1", nodes.getJSONObject(1).getString("name"));
  }

  @Test public void importsVerifiedSingBoxOutboundsOnly() throws Exception {
    String data = """
        {"outbounds":[
          {"type":"selector","tag":"auto"},
          {"type":"anytls","tag":"A","server":"a.example","server_port":443,"password":"p",
           "tls":{"enabled":true,"insecure":true}},
          {"type":"hysteria2","tag":"B","server":"b.example","server_port":443,"password":"p",
           "tls":{"enabled":true,"server_name":"sni.example"},
           "obfs":{"type":"salamander","password":"abcd"}}
        ]}
        """;
    JSONArray nodes = ProxySubscription.parse(data);
    assertEquals(1, nodes.length());
    assertEquals("B", nodes.getJSONObject(0).getString("name"));
    assertEquals("sni.example", nodes.getJSONObject(0).getString("sni"));
    assertEquals("abcd", nodes.getJSONObject(0).getString("obfsPassword"));
  }

  @Test public void doesNotExposeBadInputsOrNetworkErrors() {
    for (String invalid : new String[] {"", "garbage!", "{secret", "vless://secret@other.example:443",
        "anytls://secret@missing-port.example", "A".repeat(1024 * 1024 + 1)}) {
      IOException error = assertThrows(IOException.class, () -> ProxySubscription.parse(invalid));
      assertFalse(error.getMessage().contains("secret"));
    }
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      throw new IOException(chain.request().url().toString());
    }).build();
    for (String url : new String[] {"http://subscription.example/?token=secret",
        "https://user:secret@subscription.example/", "https://subscription.example/?token=secret"}) {
      IOException error = assertThrows(IOException.class, () -> ProxySubscription.fetch(client, url));
      assertFalse(error.getMessage().contains("secret"));
      assertNull(error.getCause());
    }
  }

  @Test public void rejectsOversizeResponsesAndHttpErrors() throws Exception {
    for (int status : new int[]{200, 302, 403, 500}) {
      OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
        assertEquals("v2rayNG/1.9.0", chain.request().header("User-Agent"));
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .message("fixture").code(status).body(ResponseBody.create(
                status == 200 ? NODE + "\n" + "a".repeat(1024 * 1024) : NODE, null)).build();
      }).build();
      assertThrows(IOException.class, () -> ProxySubscription.fetch(client, "https://subscription.example/"));
    }
  }

  @Test public void blocksLocalIpLiteralsBeforeStartingTheCall() throws Exception {
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      assertEquals("192.0.2.1", chain.request().url().host());
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .message("fixture").code(200).body(ResponseBody.create(NODE, null)).build();
    }).build();
    for (String host : new String[]{"127.0.0.1", "10.1.2.3", "[::1]", "[fe80::1]"})
      assertThrows(IOException.class, () -> ProxySubscription.fetch(client, "https://" + host + "/sub"));
    assertEquals(1, ProxySubscription.fetch(client, "https://192.0.2.1:4800/sub").length());
  }
}
