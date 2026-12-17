package org.javpilot.mobile;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Test;

public class AppProxyDeviceTest {
  @Test public void subscriptionRestoreIsEncryptedAndDoesNotChangeTheRoute() throws Exception {
    Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    SharedPreferences prefs = app.getSharedPreferences("test_proxy_sync", Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    AtomicInteger fetches = new AtomicInteger();
    String url = "https://example.com/sub?token=example";
    AppProxy proxy = new AppProxy(app, prefs, link -> {
      assertEquals(url, link);
      fetches.incrementAndGet();
      return ProxySubscription.parse("anytls://secret123@a.example:443#one");
    });
    JSONObject empty = new JSONObject();
    try {
      DavSubscription.Link first = new DavSubscription.Link(url, 5);
      proxy.mergeLink(DavSubscription.open(DavSubscription.seal(first, "fixture"), "fixture"));
      JSONObject state = proxy.request("proxySettings", empty);
      assertTrue(state.getBoolean("needsRefresh"));
      assertFalse(state.getBoolean("enabled"));
      assertFalse(state.toString().contains("example.com"));
      assertFalse(prefs.getAll().toString().contains("example.com"));
      assertEquals(0, fetches.get());
      assertFalse(proxy.request("proxyRefresh", empty).getBoolean("needsRefresh"));
      assertEquals(first, proxy.mergeLink(DavSubscription.NONE));
      proxy.request("proxyApply", new JSONObject().put("enabled", true).put("selected", 0));
      ProxyRelay active = proxy.current();
      proxy.mergeLink(new DavSubscription.Link("https://other.example/new", 6));
      assertSame(active, proxy.current());
      assertEquals(1, fetches.get());
      proxy.mergeLink(new DavSubscription.Link("", 7));
      assertSame(active, proxy.current());
      assertFalse(proxy.request("proxySettings", empty).getBoolean("hasLink"));
      proxy.request("proxyClear", empty);
      assertTrue(proxy.mergeLink(first).url().isEmpty());
      assertFalse(proxy.request("proxySettings", empty).getBoolean("configured"));
    } finally {
      proxy.request("proxyClear", empty);
      prefs.edit().clear().commit();
    }
  }

  @Test public void encryptedSettingsAndPackagedRelaySurviveRecreation() throws Exception {
    Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
    SharedPreferences prefs = app.getSharedPreferences("test_proxy", Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    String one = "anytls://secret123@a.example:443#one";
    String two = "hysteria2://secret456@b.example:443#two";
    AtomicInteger fetches = new AtomicInteger();
    AppProxy.Subscription source = url -> {
      assertEquals("https://example.com/subscription", url);
      return switch (fetches.incrementAndGet()) {
        case 1 -> ProxySubscription.parse(one + "\n" + two);
        case 2 -> ProxySubscription.parse(two + "\n" + one);
        default -> throw new IOException("offline");
      };
    };
    AppProxy proxy = new AppProxy(app, prefs, source);
    JSONObject empty = new JSONObject();
    try {
      assertNull(proxy.current());
      JSONObject state = proxy.request("proxyRefresh",
          new JSONObject().put("url", "https://example.com/subscription"));
      assertFalse(state.getBoolean("enabled"));
      assertEquals(2, state.getJSONArray("nodes").length());
      for (String secret : new String[]{"secret123", "secret456", "example.com", "a.example"}) {
        assertFalse(state.toString().contains(secret));
        assertFalse(prefs.getAll().toString().contains(secret));
      }
      JSONObject apply = new JSONObject().put("enabled", true).put("selected", 1);
      proxy.request("proxyApply", apply);
      ProxyRelay first = proxy.current();
      assertTrue(first.alive());
      assertEquals(0, proxy.request("proxyRefresh", empty).getInt("selected"));
      ProxyRelay next = proxy.current();
      assertNotEquals(first.authorization, next.authorization);
      try {
        proxy.request("proxyRefresh", empty);
        fail();
      } catch (IOException expected) {
        assertSame(next, proxy.current());
      }
      next.close();
      proxy = new AppProxy(app, prefs, source);
      assertTrue(proxy.current().alive());
      proxy.request("proxyApply", apply.put("enabled", false).put("selected", 0));
      assertNull(proxy.current());
      assertTrue(proxy.request("proxySettings", empty).getBoolean("configured"));
      prefs.edit().putString("secret", "broken").putBoolean("enabled", true).commit();
      try {
        proxy.current();
        fail("Invalid settings must block the request");
      } catch (IOException expected) {
        assertFalse(proxy.request("proxySettings", empty).getString("error").isEmpty());
      }
    } finally {
      proxy.request("proxyClear", empty);
    }
    assertFalse(prefs.contains("secret"));
    assertNull(proxy.current());
  }
}
