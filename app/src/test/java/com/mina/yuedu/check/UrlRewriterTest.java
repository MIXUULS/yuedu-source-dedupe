package com.mina.yuedu.check;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 重定向修复：把书源里所有旧域名改写成新域名。
 *
 * 移植自 Issue #1 用户提供的 {@code 书源重定向修复.sh} 思路，
 * 但改成只替换「完整主机」，避免 a.com 误伤 xna.com。
 */
public class UrlRewriterTest {

  private static SourceRecord src(String name, String url, Map<String, Object> extra) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    if (extra != null) raw.putAll(extra);
    return new SourceRecord(0, name, url, raw);
  }

  private static Map<String, String> map(String from, String to) {
    Map<String, String> m = new LinkedHashMap<>();
    m.put(from, to);
    return m;
  }

  // ---------- 基本替换 ----------

  @Test public void rewritesBookSourceUrl() {
    SourceRecord s = src("A", "https://old.com", null);
    UrlRewriter.Rewrite r = UrlRewriter.rewrite(s, map("https://old.com", "https://new.com"));
    assertTrue(r.changed());
    assertTrue("应记录改动字段", r.changedFields.contains("bookSourceUrl"));
    assertEquals("https://new.com", r.patched.get("bookSourceUrl"));
  }

  /** 规则里的旧域名也要一起改——这是脚本最有价值的部分。 */
  @Test public void rewritesNestedRuleFields() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://old.com/search?q={{key}}");
    Map<String, Object> rs = new LinkedHashMap<>();
    rs.put("bookList", "https://old.com/api/list");
    extra.put("ruleSearch", rs);

    UrlRewriter.Rewrite r = UrlRewriter.rewrite(src("A", "https://old.com", extra),
        map("https://old.com", "https://new.com"));

    assertEquals("https://new.com/search?q={{key}}", r.patched.get("searchUrl"));
    @SuppressWarnings("unchecked")
    Map<String, Object> patchedRule = (Map<String, Object>) r.patched.get("ruleSearch");
    assertEquals("https://new.com/api/list", patchedRule.get("bookList"));
    assertTrue(r.changedFields.contains("searchUrl"));
    assertTrue(r.changedFields.contains("ruleSearch"));
  }

  /** List 里的字符串同样要改。 */
  @Test public void rewritesStringsInsideLists() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("exploreUrl", Arrays.asList("https://old.com/a", "https://old.com/b"));
    UrlRewriter.Rewrite r = UrlRewriter.rewrite(src("A", "https://old.com", extra),
        map("https://old.com", "https://new.com"));
    @SuppressWarnings("unchecked")
    List<String> out = (List<String>) r.patched.get("exploreUrl");
    assertEquals("https://new.com/a", out.get(0));
    assertEquals("https://new.com/b", out.get(1));
  }

  // ---------- 域名边界（最容易出 bug 的地方） ----------

  /** 关键回归：a.com 不能误伤 xna.com。 */
  @Test public void doesNotTouchSimilarDomain() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://xna.com/search");
    UrlRewriter.Rewrite r = UrlRewriter.rewrite(src("A", "https://a.com", extra),
        map("https://a.com", "https://b.com"));
    assertEquals("相似域名不应被改",
        "https://xna.com/search", r.patched.get("searchUrl"));
  }

  /** 后缀相同的域名也不能误伤：a.com vs ba.com。 */
  @Test public void doesNotTouchSuffixDomain() {
    assertEquals("https://ba.com/x",
        UrlRewriter.rewriteString("https://ba.com/x",
            Arrays.asList("https://a.com"), map("https://a.com", "https://b.com")));
  }

  /** 子域名算不同主机，不应被父域名规则误改。 */
  @Test public void doesNotTouchSubdomain() {
    assertEquals("https://m.a.com/x",
        UrlRewriter.rewriteString("https://m.a.com/x",
            Arrays.asList("https://a.com"), map("https://a.com", "https://b.com")));
  }

  /** 同一个字符串里出现多次都要改。 */
  @Test public void rewritesAllOccurrences() {
    String out = UrlRewriter.rewriteString(
        "https://a.com/x?ref=https://a.com/y",
        Arrays.asList("https://a.com"), map("https://a.com", "https://b.com"));
    assertEquals("https://b.com/x?ref=https://b.com/y", out);
  }

  /** 长域名优先替换，避免短域名先改坏长域名。 */
  @Test public void longerHostWins() {
    Map<String, String> m = new LinkedHashMap<>();
    m.put("https://a.com", "https://x.com");
    m.put("https://sub.a.com", "https://y.com");
    String out = UrlRewriter.rewriteString("https://sub.a.com/p", Arrays.asList(
        "https://a.com", "https://sub.a.com"), m);
    assertEquals("应先匹配更长的 sub.a.com", "https://y.com/p", out);
  }

  // ---------- 不该动的东西 ----------

  /** bookSourceName 是用户起的名字，即使含域名也不改。 */
  @Test public void doesNotRewriteName() {
    SourceRecord s = src("a.com书源", "https://a.com", null);
    UrlRewriter.Rewrite r = UrlRewriter.rewrite(s, map("https://a.com", "https://b.com"));
    assertEquals("名字不该改", "a.com书源", r.patched.get("bookSourceName"));
    assertEquals("URL 该改", "https://b.com", r.patched.get("bookSourceUrl"));
  }

  /** 没有命中任何旧域名时，changed 为 false。 */
  @Test public void unchangedWhenNoMatch() {
    UrlRewriter.Rewrite r = UrlRewriter.rewrite(src("A", "https://other.com", null),
        map("https://a.com", "https://b.com"));
    assertFalse(r.changed());
  }

  @Test public void nullAndEmptySafe() {
    assertNotNull(UrlRewriter.rewrite(null, map("https://a.com", "https://b.com")));
    assertFalse(UrlRewriter.rewrite(src("A", "https://a.com", null),
        new LinkedHashMap<String, String>()).changed());
    assertFalse(UrlRewriter.rewrite(src("A", "https://a.com", null), null).changed());
  }

  /** 相同映射（from == to）不应产生改动。 */
  @Test public void identicalMappingIsNoop() {
    assertFalse(UrlRewriter.rewrite(src("A", "https://a.com", null),
        map("https://a.com", "https://a.com")).changed());
  }

  // ---------- host 归一化 ----------

  @Test public void normalizeHostStripsPathAndLowercases() {
    assertEquals("https://a.com", UrlRewriter.normalizeHost("https://A.com/books?x=1"));
    assertEquals("http://a.com", UrlRewriter.normalizeHost("HTTP://a.com"));
    assertNull(UrlRewriter.normalizeHost("ftp://a.com"));
    assertNull(UrlRewriter.normalizeHost("not a url"));
    assertNull(UrlRewriter.normalizeHost(null));
  }
}
