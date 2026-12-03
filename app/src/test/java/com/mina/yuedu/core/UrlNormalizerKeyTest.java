package com.mina.yuedu.core;

import com.mina.yuedu.model.DedupeMode;
import org.junit.Test;

import java.net.URISyntaxException;

import static org.junit.Assert.*;

/**
 * 去重 key 生成的回归测试。
 *
 * <p>这个类是去重正确性的根：两个书源算不算重复，完全取决于
 * {@link UrlNormalizer#key(String, DedupeMode)} 是否把「同一个站」映射到同一个字符串。
 * 历史上这里出过两个真实事故：
 *
 * <ol>
 *   <li>用 {@code URI.getHost()} 判空 → 中文域名和下划线主机会返回 null，
 *       合法书源被整条判成「非法 URL」丢弃</li>
 *   <li>忽略 {@code #后缀} 身份标签 → 同一站的 #简体 / #🎃 两个书源被误合并</li>
 * </ol>
 *
 * 所以这里把每个模式的行为、以及那两个坑，都写成回归。
 */
public class UrlNormalizerKeyTest {

  // ══════════════ 四种模式的基本语义 ══════════════

  /** 标准模式：不同路径算不同源；末尾斜杠归一。 */
  @Test public void standardKeepsPathButTrimsTrailingSlash() {
    assertEquals("https://a.com/x", key("https://a.com/x", DedupeMode.STANDARD));
    assertEquals("https://a.com/x", key("https://a.com/x/", DedupeMode.STANDARD));
    assertNotEquals("路径不同应算不同源",
        key("https://a.com/x", DedupeMode.STANDARD),
        key("https://a.com/y", DedupeMode.STANDARD));
  }

  /** 激进模式：只看主机，路径与查询全忽略。 */
  @Test public void aggressiveKeepsOnlyHost() {
    String a = key("https://a.com/x?y=1", DedupeMode.AGGRESSIVE);
    String b = key("https://a.com/other", DedupeMode.AGGRESSIVE);
    assertEquals("a.com", a);
    assertEquals("激进模式下同主机不同路径应合并", a, b);
  }

  /** 名称模式在 DedupeEngine 里走 NameSimilarity，不经过 UrlNormalizer；
   *  这里只确认 key() 对 NAME 回落到 completeKey（保留全部 query）。 */
  @Test public void nameModeFallsBackToCompleteKey() throws Exception {
    assertEquals(UrlNormalizer.completeKey("https://a.com/x?b=2&a=1"),
        UrlNormalizer.key("https://a.com/x?b=2&a=1", DedupeMode.NAME));
  }
  // ══════════════ 坑 1：中文域名 / 下划线主机 ══════════════

  /** 中文域名必须能生成 key，不能抛「missing host」。 */
  @Test public void chineseDomainIsAccepted() {
    String k = key("https://例子.测试/x", DedupeMode.STANDARD);
    assertNotNull(k);
    assertTrue("应包含 punycode 或原域名，实际: " + k,
        k.contains("xn--") || k.contains("例子"));
  }

  /** 带下划线的主机名同样不能丢。 */
  @Test public void hostWithUnderscoreIsAccepted() {
    String k = key("https://a_b.com/x", DedupeMode.STANDARD);
    assertNotNull(k);
    assertTrue("应保留主机名，实际: " + k, k.contains("a_b.com"));
  }

  /** IPv4 地址正常工作。 */
  @Test public void ipv4HostWorks() {
    assertEquals("https://192.168.1.1/x", key("https://192.168.1.1/x", DedupeMode.STANDARD));
  }

  // ══════════════ 坑 2：#身份标签 ══════════════

  /** 同站不同 #标签是不同源，不能合并。 */
  @Test public void identityTagKeepsSourcesSeparate() {
    String a = key("https://a.com#简体", DedupeMode.STANDARD);
    String b = key("https://a.com#🎃", DedupeMode.STANDARD);
    assertNotEquals("不同身份标签不应合并", a, b);
    assertTrue("#标签应保留在 key 里，实际: " + a, a.endsWith("#简体"));
  }

  /** 没有 #标签时不追加多余的 #。 */
  @Test public void noIdentityTagNoHash() {
    assertFalse(key("https://a.com", DedupeMode.STANDARD).contains("#"));
  }

  /** requestUrl() 只取井号前的传输地址。 */
  @Test public void requestUrlStripsIdentity() throws Exception {
    assertEquals("https://a.com/x", UrlNormalizer.requestUrl("https://a.com/x#简体"));
    assertEquals("https://a.com/x", UrlNormalizer.requestUrl("https://a.com/x"));
  }

  // ══════════════ 跟踪参数剥离 ══════════════

  /** 标准模式剥离常见跟踪参数。 */
  @Test public void standardStripsTrackingParams() {
    String a = key("https://a.com/x?utm_source=wx&id=1", DedupeMode.STANDARD);
    String b = key("https://a.com/x?id=1", DedupeMode.STANDARD);
    assertEquals("utm_source 应被剥离后与无跟踪参数的相同", b, a);
  }

  /** 完整模式（completeKey，NAME 的回落路径）保留所有查询参数。 */
  @Test public void completeKeyKeepsTrackingParams() throws Exception {
    String a = UrlNormalizer.completeKey("https://a.com/x?utm_source=wx&id=1");
    assertTrue("完整模式不应剥离 utm_source，实际: " + a, a.contains("utm_source"));
  }
  /** 严格模式保留全部 query，不剥跟踪参数（最接近原始身份）。 */
  @Test public void strictKeepsTrackingParams() {
    String a = key("https://a.com/x?utm_source=wx", DedupeMode.STRICT);
    assertTrue("严格模式不应剥离 utm_source，实际: " + a, a.contains("utm_source"));
  }

  /** 查询参数顺序不影响 key（排序后比较）。 */
  @Test public void queryOrderDoesNotMatter() {
    assertEquals(key("https://a.com?b=2&a=1", DedupeMode.STANDARD),
        key("https://a.com?a=1&b=2", DedupeMode.STANDARD));
  }

  // ══════════════ 端口与大小写 ══════════════

  /** 默认端口不写进 key；非默认端口保留。 */
  @Test public void defaultPortOmitted() {
    assertEquals(key("https://a.com/x", DedupeMode.STANDARD),
        key("https://a.com:443/x", DedupeMode.STANDARD));
    assertTrue(key("https://a.com:8443/x", DedupeMode.STANDARD).contains(":8443"));
  }

  /** 主机与 scheme 大小写归一。 */
  @Test public void hostAndSchemeLowercased() {
    assertEquals(key("https://a.com/x", DedupeMode.STANDARD),
        key("HTTPS://A.COM/x", DedupeMode.STANDARD));
  }

  // ══════════════ 严格模式：www / m 站归一 ══════════════

  /** 严格模式把 www / m / wap / mobile 归到裸域。 */
  @Test public void strictCollapsesMobilePrefixes() {
    String base = key("https://a.com/x", DedupeMode.STRICT);
    for (String prefix : new String[]{"www.", "m.", "wap.", "mobile."}) {
      assertEquals(prefix + " 应归一到裸域",
          base, key("https://" + prefix + "a.com/x", DedupeMode.STRICT));
    }
  }

  /** 标准模式不做这个归一（保持「不同主机就是不同源」）。 */
  @Test public void standardDoesNotCollapseMobilePrefixes() {
    assertNotEquals(key("https://a.com/x", DedupeMode.STANDARD),
        key("https://m.a.com/x", DedupeMode.STANDARD));
  }

  /** 裸域本身以 www 开头的（www.com）不能被剥成 "com"。 */
  @Test public void strictDoesNotStripBareWwwDomain() {
    assertEquals("www.com", UrlNormalizer.normalizeMobileHost("www.com"));
  }

  /** 剥完只剩顶级域的不能剥。 */
  @Test public void strictDoesNotStripToTld() {
    assertEquals("m.com", UrlNormalizer.normalizeMobileHost("m.com"));
  }

  /** IPv4 / IPv6 不碰。 */
  @Test public void normalizeMobileHostSkipsIp() {
    assertEquals("192.168.1.1", UrlNormalizer.normalizeMobileHost("192.168.1.1"));
    assertEquals("::1", UrlNormalizer.normalizeMobileHost("::1"));
  }

  /** 激进模式的 hostKey 剥 www 但保留主机。 */
  @Test public void aggressiveStripsWww() {
    assertEquals(key("https://a.com/x", DedupeMode.AGGRESSIVE),
        key("https://www.a.com/y", DedupeMode.AGGRESSIVE));
  }

  // ══════════════ 非法输入 ══════════════

  @Test public void rejectsNullOrEmpty() {
    assertThrows(URISyntaxException.class, () -> UrlNormalizer.key(null, DedupeMode.STANDARD));
    assertThrows(URISyntaxException.class, () -> UrlNormalizer.key("", DedupeMode.STANDARD));
    assertThrows(URISyntaxException.class, () -> UrlNormalizer.key("   ", DedupeMode.STANDARD));
  }

  @Test public void rejectsMissingScheme() {
    assertThrows(URISyntaxException.class, () -> UrlNormalizer.key("a.com/x", DedupeMode.STANDARD));
  }

  /** 非 http(s) 协议一律拒绝（ftp / file / javascript 等）。 */
  @Test public void rejectsNonHttpScheme() {
    for (String s : new String[]{"ftp://a.com/x", "file:///x", "javascript:alert(1)"}) {
      try {
        UrlNormalizer.key(s, DedupeMode.STANDARD);
        fail("应拒绝非 http 协议: " + s);
      } catch (URISyntaxException expected) {
        // ok
      }
    }
  }

  /** 只有 #标签没有传输地址的也要拒绝。 */
  @Test public void rejectsIdentityOnly() {
    assertThrows(URISyntaxException.class, () -> UrlNormalizer.key("#简体", DedupeMode.STANDARD));
  }

  // ══════════════ 工具 ══════════════

  private static String key(String raw, DedupeMode mode) {
    try {
      return UrlNormalizer.key(raw, mode);
    } catch (URISyntaxException e) {
      throw new AssertionError("key 生成失败，不该抛异常：" + raw, e);
    }
  }
}