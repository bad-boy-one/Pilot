package org.javpilot.mobile;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** One loopback endpoint, with a fresh per-process capability sent only on CONNECT. */
final class ProxyRelay implements Closeable {
  private final Process process;
  final Proxy endpoint;
  final String authorization;

  private ProxyRelay(Process process, int port, String authorization) {
    this.process = process;
    this.endpoint = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port));
    this.authorization = authorization;
  }

  static ProxyRelay start(File program, JSONObject node) throws IOException {
    Process process = null;
    try {
      byte[] token = new byte[32];
      new SecureRandom().nextBytes(token);
      String auth = "Bearer " + Base64.getEncoder().encodeToString(token);
      String config = new JSONObject().put("node", node).put("authorization", auth) + "\n";
      ProcessBuilder builder = new ProcessBuilder(program.getAbsolutePath());
      builder.environment().put("SSL_CERT_DIR",
          "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");
      process = builder.start();
      Process child = process;
      FutureTask<Integer> ready = new FutureTask<>(() -> {
        // Keep the pipe open until close(). Never expose credentials in argv, files or logs.
        child.getOutputStream().write(config.getBytes(StandardCharsets.UTF_8));
        child.getOutputStream().flush();
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(child.getInputStream(), StandardCharsets.US_ASCII));
        return Integer.parseInt(reader.readLine());
      });
      new Thread(ready, "Pilot proxy startup").start();
      int port = ready.get(5, TimeUnit.SECONDS);
      if (port <= 0 || port > 65535 || !process.isAlive()) throw new IOException();
      return new ProxyRelay(process, port, auth);
    } catch (Exception e) {
      if (process != null) process.destroy();
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IOException("应用内代理启动失败，请重试或停用代理");
    }
  }

  boolean alive() { return process.isAlive(); }

  @Override public void close() {
    try { process.getOutputStream().close(); } catch (IOException ignored) {}
    process.destroy();
  }
}
