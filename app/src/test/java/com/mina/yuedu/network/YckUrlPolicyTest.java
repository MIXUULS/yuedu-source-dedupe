package com.mina.yuedu.network;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * YCK 页面白名单的测试。
 *
 * <p>这是一条安全边界：YCK 页面里会加载第三方站点内容，如果白名单能被绕过，
 * 恶意页面就能把用户导到任意站，甚至把书源 JSON 外泄。
 * 所以这里的重点是「绕过尝试必须全部失败」。
 */
public class YckUrlPolicyTest {

  // ══════════════ 允许的域 ══════════════

  @Test public void allowsKnownYckDomains() {
    for (String d : new String[]{"yckceo.vip", "yckceo.com", "yck2026.fun", "yck2026.top"}) {
      assertTrue("应允许 " + d, YckUrlPolicy.allowed("https://" + d + "/x"));
    }
  }

  @Test public void allowsSubdomainsOfKnownDomains() {
    assertTrue(YckUrlPolicy.allowed("https://www.yckceo.com/yuedu/shuyuans/index.html"));
    assertTrue(YckUrlPolicy.allowed("https://img.yck2026.fun/a.png"));
  }

  @Test public void allowsHttpToo() {
    assertTrue("http 也应允许（YCK 站点可能不支持 https）",
        YckUrlPolicy.allowed("http://www.yckceo.com/x"));
  }

  // ══════════════ 绕过尝试 ══════════════

  /** 后缀拼接不能绕过：yckceo.com.evil.com 不是 yckceo.com 的子域。 */
  @Test public void rejectsSuffixConcatenation() {
    assertFalse(YckUrlPolicy.allowed("https://yckceo.com.evil.com/x"));
    assertFalse(YckUrlPolicy.allowed("https://yck2026.fun.attacker.net/x"));
  }

  /** 前缀拼接不能绕过。 */
  @Test public void rejectsPrefixConcatenation() {
    assertFalse(YckUrlPolicy.allowed("https://evilyckceo.com/x"));
    assertFalse(YckUrlPolicy.allowed("https://notyck2026.fun/x"));
  }

  /** userInfo 里的域名不能骗过检查（host 才是真正的目标）。 */
  @Test public void rejectsUserInfoTrick() {
    assertFalse("userInfo 里的 yckceo.com 不算，实际 host 是 evil.com",
        YckUrlPolicy.allowed("https://yckceo.com@evil.com/x"));
  }

  @Test public void rejectsUnknownDomains() {
    assertFalse(YckUrlPolicy.allowed("https://evil.com/x"));
    assertFalse(YckUrlPolicy.allowed("https://google.com"));
  }

  @Test public void rejectsMalformed() {
    assertFalse(YckUrlPolicy.allowed(null));
    assertFalse(YckUrlPolicy.allowed(""));
    assertFalse(YckUrlPolicy.allowed("not a url"));
    assertFalse(YckUrlPolicy.allowed("javascript:alert(1)"));
  }

  @Test public void rejectsNonHttpSchemesEvenWhenHostIsAllowed() {
    assertFalse(YckUrlPolicy.allowed("file://yckceo.com/page.html"));
    assertFalse(YckUrlPolicy.allowed("ftp://yckceo.com/page.html"));
    assertFalse(YckUrlPolicy.allowed("file:///android_asset/collect.js"));
  }

  // ══════════════ 静态资源例外 ══════════════

  /** 第三方静态资源（图片/字体/css/js）允许，否则页面显示不出来。 */
  @Test public void allowsThirdPartyStaticAssets() {
    for (String ext : new String[]{"png", "jpg", "jpeg", "gif", "webp", "svg", "ico",
        "woff", "woff2", "ttf", "css", "js"}) {
      assertTrue("应允许第三方 ." + ext,
          YckUrlPolicy.staticResource("https://cdn.other.com/a." + ext));
    }
  }

  /** **第三方 JSON 一律拦截**——这是防书源数据外泄的关键。 */
  @Test public void blocksThirdPartyJson() {
    assertFalse("第三方 json 必须拦截",
        YckUrlPolicy.staticResource("https://evil.com/steal.json"));
    assertFalse(YckUrlPolicy.staticResource("https://cdn.other.com/data.json?v=1"));
  }

  /** YCK 自己的域所有资源都允许。 */
  @Test public void allowsAnyResourceOnYckDomain() {
    assertTrue(YckUrlPolicy.staticResource("https://www.yckceo.com/yuedu/shuyuan.json"));
    assertTrue(YckUrlPolicy.staticResource("https://www.yckceo.com/anything"));
  }

  @Test public void staticResourceRejectsBadInput() {
    assertFalse(YckUrlPolicy.staticResource(null));
    assertFalse(YckUrlPolicy.staticResource("https://a.com/noext"));
    assertFalse(YckUrlPolicy.staticResource("https://a.com/"));
  }

  @Test public void staticResourceRejectsNonHttpSchemes() {
    assertFalse(YckUrlPolicy.staticResource("file:///android_asset/collect.js"));
    assertFalse(YckUrlPolicy.staticResource("ftp://cdn.other.com/collect.js"));
  }

  // ══════════════ 可收集链接 ══════════════

  /** 只有 .json 或 /d/xxx 形式才算可收集。 */
  @Test public void collectableAcceptsJsonAndShortLinks() {
    assertTrue(YckUrlPolicy.collectable("https://www.yckceo.com/yuedu/shuyuan/json/a.json"));
    assertTrue(YckUrlPolicy.collectable("https://www.yckceo.com/d/abc123"));
  }

  /** 非 YCK 域即使路径像 json 也不能收集。 */
  @Test public void collectableRejectsForeignDomain() {
    assertFalse(YckUrlPolicy.collectable("https://evil.com/yuedu/shuyuan/json/a.json"));
    assertFalse(YckUrlPolicy.collectable("https://evil.com/d/abc123"));
  }

  /** YCK 域但路径不是 json / d 形态的，不收集。 */
  @Test public void collectableRejectsOtherPaths() {
    assertFalse(YckUrlPolicy.collectable("https://www.yckceo.com/yuedu/shuyuans/index.html"));
    assertFalse(YckUrlPolicy.collectable("https://www.yckceo.com/d/a/b"));
  }

  @Test public void jsonDetectsOnlyJsonOnYck() {
    assertTrue(YckUrlPolicy.json("https://www.yckceo.com/yuedu/shuyuan/json/a.json"));
    assertTrue(YckUrlPolicy.json("https://www.yckceo.com/a.JSON"));
    assertFalse(YckUrlPolicy.json("https://www.yckceo.com/a.html"));
    assertFalse("外来域 json 不算", YckUrlPolicy.json("https://evil.com/a.json"));
  }

  // ══════════════ YckSite ══════════════

  @Test public void siteFromPreference() {
    assertEquals(YckSite.MAIN, YckSite.fromPreference("main"));
    assertEquals(YckSite.BACKUP, YckSite.fromPreference("backup"));
    assertEquals(YckSite.RELEASE, YckSite.fromPreference("release"));
  }

  /** 未知 / null 偏好回落到主站，不能返回 null 让调用方 NPE。 */
  @Test public void siteFallsBackToMain() {
    assertEquals(YckSite.MAIN, YckSite.fromPreference("unknown"));
    assertEquals(YckSite.MAIN, YckSite.fromPreference(null));
    assertEquals(YckSite.MAIN, YckSite.fromPreference(""));
  }

  /** 每个站点的入口 URL 必须落在白名单域内，否则页面根本打不开。 */
  @Test public void everySiteEntryUrlIsAllowed() {
    for (YckSite s : YckSite.values()) {
      assertTrue(s.name() + " 的入口 URL 应通过白名单: " + s.entryUrl(),
          YckUrlPolicy.allowed(s.entryUrl()));
      assertNotNull(s.label());
      assertFalse(s.label().isEmpty());
      assertNotNull(s.preference());
    }
  }
}
