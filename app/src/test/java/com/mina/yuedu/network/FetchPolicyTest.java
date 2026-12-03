package com.mina.yuedu.network;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import static org.junit.Assert.*;

/**
 * 下载策略的测试：主机聚合、重试判定、退避时长。
 *
 * <p>这些判定直接决定「一个失败的下载要不要重试」：
 * <ul>
 *   <li>把不可恢复的失败（DNS 解析不了）判成可重试 → 白等 3 次超时</li>
 *   <li>把可恢复的失败（连接被重置）判成不可重试 → 本来能拿到的书源丢了</li>
 * </ul>
 * 另外 {@link FetchPolicy#hostKey} 决定「哪些 URL 算同一个站」，
 * 它直接影响同域并发限制是否生效——算错就会把几十个请求同时打到一台服务器上。
 */
public class FetchPolicyTest {

  // ══════════════ hostKey：同域聚合 ══════════════

  /** 同主机不同路径归为同一个 key。 */
  @Test public void hostKeyIgnoresPathAndQuery() {
    assertEquals("a.com", FetchPolicy.hostKey("https://a.com/x/y?z=1"));
    assertEquals(FetchPolicy.hostKey("https://a.com/x"),
        FetchPolicy.hostKey("https://a.com/other/path"));
  }

  /** www 前缀被剥掉：www.a.com 与 a.com 算同一个站。 */
  @Test public void hostKeyStripsWww() {
    assertEquals("a.com", FetchPolicy.hostKey("https://www.a.com/x"));
    assertEquals(FetchPolicy.hostKey("https://a.com/x"),
        FetchPolicy.hostKey("https://www.a.com/y"));
  }

  /** 主机名小写归一。 */
  @Test public void hostKeyLowercases() {
    assertEquals("a.com", FetchPolicy.hostKey("https://A.CoM/x"));
  }

  /** 端口不影响主机聚合（同域并发限制按主机算，不按端口）。 */
  @Test public void hostKeyIgnoresPort() {
    assertEquals("a.com", FetchPolicy.hostKey("https://a.com:8443/x"));
  }

  /** 不同子域算不同站（只有 www 被特殊处理）。 */
  @Test public void hostKeyKeepsOtherSubdomains() {
    assertEquals("m.a.com", FetchPolicy.hostKey("https://m.a.com/x"));
    assertNotEquals(FetchPolicy.hostKey("https://m.a.com/x"),
        FetchPolicy.hostKey("https://a.com/x"));
  }

  /** null 返回空串而不是抛异常。 */
  @Test public void hostKeyHandlesNull() {
    assertEquals("", FetchPolicy.hostKey(null));
  }

  /** 非法 URL 回退成去掉首尾空白的原始串，保证总能分组。 */
  @Test public void hostKeyFallsBackForMalformed() {
    assertEquals("not a url", FetchPolicy.hostKey("  not a url  "));
  }

  // ══════════════ origin：Referer 构造 ══════════════

  @Test public void originBuildsSchemeHostSlash() {
    assertEquals("https://a.com/", FetchPolicy.origin("https://a.com/x/y"));
    assertEquals("http://b.com/", FetchPolicy.origin("http://b.com"));
  }

  /** 非法或 null 返回 null，调用方据此不发 Referer。 */
  @Test public void originReturnsNullForBadInput() {
    assertNull(FetchPolicy.origin(null));
    assertNull(FetchPolicy.origin("not a url"));
  }

  // ══════════════ backoffMs：退避 ══════════════

  /** 第一次失败退避短，之后固定长退避。 */
  @Test public void backoffGrowsThenStabilizes() {
    assertEquals("首次失败用短退避", 400L, FetchPolicy.backoffMs(1));
    assertEquals(1200L, FetchPolicy.backoffMs(2));
    assertEquals("两次以上保持同样的长退避", 1200L, FetchPolicy.backoffMs(3));
    assertEquals(1200L, FetchPolicy.backoffMs(10));
  }

  /** 非法输入（0 / 负数）也走短退避，不能返回负值。 */
  @Test public void backoffHandlesZeroAndNegative() {
    assertEquals(400L, FetchPolicy.backoffMs(0));
    assertEquals(400L, FetchPolicy.backoffMs(-1));
    assertTrue("退避时间不应为负", FetchPolicy.backoffMs(-5) > 0);
  }

  // ══════════════ isRetryable：可重试判定 ══════════════

  /** 超时可重试。 */
  @Test public void timeoutIsRetryable() {
    assertTrue(FetchPolicy.isRetryable(new SocketTimeoutException("timeout")));
  }

  /** 连接被拒可重试（服务端可能临时不可用）。 */
  @Test public void connectExceptionIsRetryable() {
    assertTrue(FetchPolicy.isRetryable(new ConnectException("refused")));
  }

  /** **DNS 解析失败不可重试**：重试三次也一样解析不了，只会白等。 */
  @Test public void unknownHostIsNotRetryable() {
    assertFalse("DNS 失败重试无意义，应立即放弃",
        FetchPolicy.isRetryable(new UnknownHostException("a.com")));
  }

  /** 通用 SocketException 可重试。 */
  @Test public void socketExceptionIsRetryable() {
    assertTrue(FetchPolicy.isRetryable(new SocketException("reset")));
  }

  /** 中断类的 IOException 只在消息含 timeout 时可重试。 */
  @Test public void interruptedIoRetryableOnlyForTimeoutMessages() {
    assertTrue(FetchPolicy.isRetryable(new InterruptedIOException("Read timed out")));
    assertTrue(FetchPolicy.isRetryable(new InterruptedIOException("TIMEOUT")));
    assertFalse("普通中断不该重试",
        FetchPolicy.isRetryable(new InterruptedIOException("cancelled")));
  }

  /** 空响应体可重试（服务端偶尔给空包）。 */
  @Test public void emptyBodyIsRetryable() {
    assertTrue(FetchPolicy.isRetryable(new IOException("empty body")));
  }

  /** 连接被重置/管道断开/传输提前结束都可重试。 */
  @Test public void connectionResetVariantsAreRetryable() {
    assertTrue(FetchPolicy.isRetryable(new IOException("Connection reset by peer")));
    assertTrue(FetchPolicy.isRetryable(new IOException("Broken pipe")));
    assertTrue(FetchPolicy.isRetryable(new IOException("unexpected end of stream")));
  }

  /** 服务端限流与网关错误可重试。 */
  @Test public void rateLimitAndGatewayErrorsAreRetryable() {
    for (String s : new String[]{"HTTP 429", "http 408", "HTTP 502", "HTTP 503", "HTTP 504"}) {
      assertTrue("应可重试: " + s, FetchPolicy.isRetryable(new IOException(s)));
    }
  }

  /** 4xx 客户端错误（404/403）不可重试：重试还是同样的结果。 */
  @Test public void clientErrorsAreNotRetryable() {
    assertFalse(FetchPolicy.isRetryable(new IOException("HTTP 404")));
    assertFalse(FetchPolicy.isRetryable(new IOException("HTTP 403")));
  }

  /** null 与无消息异常安全返回 false。 */
  @Test public void nullAndMessagelessAreNotRetryable() {
    assertFalse(FetchPolicy.isRetryable(null));
    assertFalse(FetchPolicy.isRetryable(new IOException()));
  }

  /** 无法识别的异常消息保守判为不可重试。 */
  @Test public void unknownMessageIsNotRetryable() {
    assertFalse(FetchPolicy.isRetryable(new IOException("something weird happened")));
  }

  // ══════════════ 常量 ══════════════

  /** 常量取值要合理：重试次数、同域并发、超时都有实际约束。 */
  @Test public void constantsAreSane() {
    assertTrue("重试次数至少 1 次", FetchPolicy.MAX_ATTEMPTS >= 1);
    assertTrue("同域并发至少 1", FetchPolicy.MAX_PER_HOST >= 1);
    assertTrue("连接超时应小于读取超时", FetchPolicy.CONNECT_TIMEOUT_MS < FetchPolicy.READ_TIMEOUT_MS);
    assertTrue("连接超时不应超过 30 秒", FetchPolicy.CONNECT_TIMEOUT_MS <= 30000);
    assertNotNull(FetchPolicy.USER_AGENT);
    assertTrue("UA 应为浏览器形态，否则站点可能拒绝", FetchPolicy.USER_AGENT.startsWith("Mozilla/"));
  }
}