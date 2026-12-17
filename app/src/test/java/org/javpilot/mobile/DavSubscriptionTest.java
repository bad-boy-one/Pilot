package org.javpilot.mobile;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.*;
import okio.Buffer;
import org.junit.Test;

public class DavSubscriptionTest {
  private static final String PASSWORD = "test-password";
  private static final DavSubscription.Link LINK =
      new DavSubscription.Link("https://example.com/sub?token=secret", 12);

  private static Request.Builder request() throws Exception {
    return new Request.Builder().url(DavFavorites.fileUrl("https://dav.example/dav/pilot/"))
        .header("Authorization", "Basic fixture");
  }

  private static Response reply(Request req, int status, byte[] bytes) {
    assertEquals("/dav/pilot/proxy-subscription.json", req.url().encodedPath());
    assertEquals("Basic fixture", req.header("Authorization"));
    return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture")
        .code(status).header("ETag", "\"old\"")
        .body(ResponseBody.create(bytes == null ? new byte[0] : bytes, null)).build();
  }

  @Test public void encryptedRoundTripAndInvalidBackupsFailClosed() throws Exception {
    byte[] encrypted = DavSubscription.seal(LINK, PASSWORD);
    assertFalse(new String(encrypted, StandardCharsets.UTF_8).contains("secret"));
    assertEquals(LINK, DavSubscription.open(encrypted, PASSWORD));
    assertThrows(IOException.class, () -> DavSubscription.open(encrypted, "wrong"));
    assertThrows(IOException.class, () -> DavSubscription.open(
        DavSubscription.seal(new DavSubscription.Link("http://example.com/sub", 5), PASSWORD), PASSWORD));
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      assertEquals("GET", chain.request().method());
      return reply(chain.request(), 200, encrypted);
    }).build();
    assertThrows(IOException.class, () -> DavSubscription.sync(client, request(), "wrong", remote -> {
      fail("Must not merge unreadable data");
      return LINK;
    }));
  }

  @Test public void createsAnIndependentBackupAndRestoresWithoutWritingAgain() throws Exception {
    AtomicReference<byte[]> stored = new AtomicReference<>();
    AtomicInteger count = new AtomicInteger();
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      Request req = chain.request();
      int step = count.getAndIncrement();
      if (step == 0) return reply(req, 404, null);
      if (step == 2) {
        assertEquals("MKCOL", req.method());
        assertEquals("/dav/pilot/", req.url().encodedPath());
        assertNull(req.header("If-None-Match"));
        return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("created")
            .code(201).body(ResponseBody.create("", null)).build();
      }
      if (step == 3) return reply(req, 404, null);
      if (step == 1 || step == 4) {
        assertEquals("PUT", req.method());
        assertEquals("*", req.header("If-None-Match"));
        Buffer buffer = new Buffer();
        req.body().writeTo(buffer);
        stored.set(buffer.readByteArray());
        return reply(req, step == 1 ? 409 : 201, null);
      }
      assertEquals("GET", req.method());
      return reply(req, 200, stored.get());
    }).build();
    assertEquals("", DavSubscription.sync(client, request(), "", remote -> LINK));
    assertEquals(0, count.get());
    DavSubscription.sync(client, request(), PASSWORD, remote -> LINK);
    DavSubscription.sync(client, request(), PASSWORD, remote -> {
      assertEquals(LINK, remote);
      return remote;
    });
    assertEquals(6, count.get());
  }

  @Test public void concurrentDeletionWinsAfterPreconditionFailure() throws Exception {
    byte[] old = DavSubscription.seal(new DavSubscription.Link("https://old.example/", 2), PASSWORD);
    byte[] deleted = DavSubscription.seal(new DavSubscription.Link("", 15), PASSWORD);
    AtomicInteger count = new AtomicInteger();
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      Request req = chain.request();
      int step = count.getAndIncrement();
      if (step == 1) {
        assertEquals("PUT", req.method());
        assertEquals("\"old\"", req.header("If-Match"));
        return reply(req, 412, null);
      }
      assertEquals("GET", req.method());
      return reply(req, 200, step == 0 ? old : deleted);
    }).build();
    String message = DavSubscription.sync(client, request(), PASSWORD,
        remote -> remote.compareTo(LINK) > 0 ? remote : LINK);
    assertTrue(message.contains("删除"));
    assertEquals(3, count.get());
  }
}
