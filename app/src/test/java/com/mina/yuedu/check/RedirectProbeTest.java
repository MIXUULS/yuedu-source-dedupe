package com.mina.yuedu.check;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class RedirectProbeTest {
  private ServerSocket server;
  private FutureTask<Void> serving;
  private String origin;
  private String landing;
  private boolean rejectHead;
  private final AtomicInteger originGets = new AtomicInteger();
  private final AtomicInteger landingGets = new AtomicInteger();

  @Before public void startServer() throws IOException {
    server = new ServerSocket();
    server.bind(new InetSocketAddress("127.0.0.1", 0));
    int port = server.getLocalPort();
    origin = "http://127.0.0.1:" + port;
    landing = "http://localhost:" + port + "/landing";
  }

  @After public void stopServer() throws Exception {
    if (server != null) server.close();
    if (serving != null) serving.get(5, TimeUnit.SECONDS);
  }

  @Test public void rejectsCrossHostBlockPageWithoutRepeatingRedirectChain() {
    serveRedirect(false);
    serveLanding(451, "text/html; charset=GBK",
        "<h1>您访问的网站已被拦截</h1>".getBytes(Charset.forName("GBK")));

    assertNull(new RedirectProbe().resolveFinalUrl(origin + "/source"));
    assertEquals(0, originGets.get());
    assertEquals(1, landingGets.get());
  }

  @Test public void fallbackGetChecksParkingWithoutAnotherRequest() {
    serveRedirect(true);
    serveLanding(200, "text/html", "<title>Buy this domain</title>".getBytes(StandardCharsets.UTF_8));

    assertNull(new RedirectProbe().resolveFinalUrl(origin + "/source"));
    assertEquals(1, originGets.get());
    assertEquals(1, landingGets.get());
  }

  @Test public void skipsBodyInspectionForSameHost() {
    serveLanding(200, "text/html", "<title>Buy this domain</title>".getBytes(StandardCharsets.UTF_8));

    assertEquals(origin + "/landing", new RedirectProbe().resolveFinalUrl(origin + "/landing"));
    assertEquals(0, landingGets.get());
  }

  @Test public void keepsLegitimateCrossHostLandingWhenNoticeIsBeyondReadCap() {
    serveRedirect(false);
    byte[] phrase = "<title>Buy this domain</title>".getBytes(StandardCharsets.UTF_8);
    byte[] page = new byte[8192 + phrase.length];
    Arrays.fill(page, 0, 8192, (byte) ' ');
    System.arraycopy(phrase, 0, page, 8192, phrase.length);
    serveLanding(200, "text/html", page);

    assertEquals(landing, new RedirectProbe().resolveFinalUrl(origin + "/source"));
    assertEquals(1, landingGets.get());
  }

  @Test public void keepsNormalCrossHostPageWithAntiFraudNews() {
    serveRedirect(false);
    serveLanding(200, "text/html; charset=utf-8",
        "<title>国家反诈中心发布安全提示</title>".getBytes(StandardCharsets.UTF_8));

    assertEquals(landing, new RedirectProbe().resolveFinalUrl(origin + "/source"));
    assertEquals(1, landingGets.get());
  }

  private void serveRedirect(boolean rejectHead) {
    this.rejectHead = rejectHead;
  }

  private void serveLanding(int status, String mime, byte[] body) {
    serving = new FutureTask<>(() -> {
      while (!server.isClosed()) {
        Socket socket;
        try {
          socket = server.accept();
        } catch (IOException e) {
          if (server.isClosed()) break;
          throw e;
        }
        try (Socket client = socket) {
          client.setSoTimeout(3000);
          BufferedReader reader = new BufferedReader(
              new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
          String request = reader.readLine();
          if (request == null) continue;
          for (String line; (line = reader.readLine()) != null && !line.isEmpty(); ) {
            // 消费请求头后再关闭连接，避免待收数据影响响应。
          }
          String[] parts = request.split(" ", 3);
          boolean get = parts[0].equals("GET");
          OutputStream out = client.getOutputStream();
          switch (parts[1]) {
            case "/source":
              if (get) originGets.incrementAndGet();
              if (rejectHead && !get) {
                sendHeaders(out, 405, "", 0);
              } else {
                sendHeaders(out, 302, "Location: " + landing + "\r\n", 0);
              }
              break;
            case "/landing":
              if (get) landingGets.incrementAndGet();
              sendHeaders(out, status, "Content-Type: " + mime + "\r\n", body.length);
              if (get) out.write(body);
              break;
            default:
              throw new AssertionError("Unexpected request: " + request);
          }
        }
      }
      return null;
    });
    Thread thread = new Thread(serving, "redirect-probe-test-http");
    thread.setDaemon(true);
    thread.start();
  }

  private static void sendHeaders(OutputStream out, int status, String headers, int contentLength)
      throws IOException {
    String response = "HTTP/1.1 " + status + " Test\r\nConnection: close\r\n"
        + headers + "Content-Length: " + contentLength + "\r\n\r\n";
    out.write(response.getBytes(StandardCharsets.US_ASCII));
  }
}
