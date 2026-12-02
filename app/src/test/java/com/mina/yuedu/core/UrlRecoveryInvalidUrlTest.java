package com.mina.yuedu.core;

import com.mina.yuedu.model.DedupeMode;
import com.mina.yuedu.model.DedupeResult;
import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Issue #1 用户真实反馈：bookSourceUrl 有值但不是 URL 时应降级到 searchUrl。
 *
 * 用户提供的附件里两个真实书源：
 * <pre>
 *   { "bookSourceName": "📂⚡番茄酱",   "bookSourceUrl": "🌙 番茄酱" }
 *   { "bookSourceName": "⚡📂松鹤阅读", "bookSourceUrl": "DQuestQBall#001" }
 * </pre>
 * 两者的 bookSourceUrl 都是「非空但非法」的标签文字，真正的地址在 searchUrl 里。
 *
 * 原实现只在 bookSourceUrl **为空** 时才降级，这类「有值但非法」的源会被
 * UrlNormalizer 判 INVALID_URL 后丢弃，用户看到的仍是「导入 N 条但只剩 M 条」。
 */
public class UrlRecoveryInvalidUrlTest {

  private static SourceRecord build(Map<String, Object> raw) {
    Object url = raw.get("bookSourceUrl");
    return new SourceRecord(0, String.valueOf(raw.get("bookSourceName")),
        url == null ? null : String.valueOf(url), raw);
  }

  /** 复刻用户附件里的第一个书源。 */
  private static SourceRecord tomato() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "📂⚡番茄酱");
    raw.put("bookSourceUrl", "🌙 番茄酱");
    raw.put("bookSourceType", 0);
    raw.put("searchUrl", "https://fq.skybook1.top/search?key={{key}}&page={{page}}");
    Map<String, Object> rs = new LinkedHashMap<>();
    rs.put("bookList", "body");
    rs.put("name", "h1");
    raw.put("ruleSearch", rs);
    raw.put("exploreUrl", "@js:\nlet sort = [];");
    return build(raw);
  }

  /** 复刻用户附件里的第二个书源。 */
  private static SourceRecord songhe() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "⚡📂松鹤阅读");
    raw.put("bookSourceUrl", "DQuestQBall#001");
    raw.put("bookSourceType", 0);
    raw.put("searchUrl", "https://newopensearch.reader.qq.com/wechat?keyword={{key}}");
    Map<String, Object> rs = new LinkedHashMap<>();
    rs.put("bookList", "body");
    rs.put("name", "h1");
    raw.put("ruleSearch", rs);
    raw.put("exploreUrl", "[{\"title\":\"男频分类\",\"url\":\"\"}]");
    return build(raw);
  }

  // ---------- 核心回归：用户报告的那个 bug ----------

  /** bookSourceUrl 是标签文字时，应从 searchUrl 恢复出真实地址。 */
  @Test public void recoversWhenBookSourceUrlIsLabel() {
    String recovered = UrlRecovery.recover(tomato());
    assertEquals("应从 searchUrl 恢复出主机", "https://fq.skybook1.top", recovered);
  }

  @Test public void recoversWhenBookSourceUrlIsGarbage() {
    String recovered = UrlRecovery.recover(songhe());
    assertEquals("https://newopensearch.reader.qq.com", recovered);
  }

  /** 两个真实书源都不应被判为无效。 */
  @Test public void realSourcesAreNotDropped() {
    DedupeResult r = DedupeEngine.run(
        java.util.Arrays.asList(tomato(), songhe()), DedupeMode.STANDARD, false);
    assertEquals("不应有任何无效源，实际: "
            + (r.getInvalid().isEmpty() ? "" : r.getInvalid().get(0).getDetail()),
        0, r.getInvalid().size());
    assertEquals("两条都应保留", 2, r.getRetained().size());
  }

  // ---------- 边界：合法 URL 不能被误改 ----------

  @Test public void keepsValidUrl() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "正常");
    raw.put("bookSourceUrl", "https://real.com");
    raw.put("searchUrl", "https://other.com/search");
    raw.put("ruleSearch", rule());
    // 已有合法 URL 时不应被 searchUrl 覆盖
    assertEquals("https://real.com", UrlRecovery.recover(build(raw)));
  }

  /** 带路径的合法 URL 也要原样保留（不能因为「看着不像主机」就替换）。 */
  @Test public void keepsValidUrlWithPath() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "A");
    raw.put("bookSourceUrl", "https://a.com/books/list?x=1");
    raw.put("searchUrl", "https://b.com/search");
    raw.put("ruleSearch", rule());
    assertEquals("https://a.com/books/list?x=1", UrlRecovery.recover(build(raw)));
  }

  /** 标签文字且 searchUrl 也没有时，返回 null（真没法救）。 */
  @Test public void returnsNullWhenNothingRecoverable() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "只有标签");
    raw.put("bookSourceUrl", "🌙 某个名字");
    raw.put("ruleSearch", rule());
    assertNull("无任何可恢复地址", UrlRecovery.recover(build(raw)));
  }

  /** 标签 + 只有规则 baseUrl 时也要能恢复。 */
  @Test public void recoversFromRuleBaseUrlWhenUrlIsLabel() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "A");
    raw.put("bookSourceUrl", "某个标签");
    Map<String, Object> rs = rule();
    rs.put("baseUrl", "https://from-rule.com");
    raw.put("ruleSearch", rs);
    assertEquals("https://from-rule.com", UrlRecovery.recover(build(raw)));
  }

  private static Map<String, Object> rule() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("bookList", "body");
    return m;
  }
}
