package com.mina.yuedu.export;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 分享前敏感字段扫描与脱敏的测试。
 *
 * <p>核心要求：
 * <ol>
 *   <li>真凭据必须被找到（Cookie / Authorization / token / password）</li>
 *   <li>脱敏副本不能破坏书源结构（否则导入方用不了）</li>
 *   <li>{@code {{key}}} 这类 legado 占位符不能被误当成凭据</li>
 *   <li>原数据绝不被修改</li>
 * </ol>
 */
public class SensitiveScannerTest {

  private static SourceRecord src(Map<String, Object> raw) {
    Object n = raw.get("bookSourceName");
    Object u = raw.get("bookSourceUrl");
    return new SourceRecord(0, n == null ? "" : String.valueOf(n),
        u == null ? null : String.valueOf(u), raw);
  }

  private static Map<String, Object> base() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "测试源");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("searchUrl", "https://a.com/s?q={{key}}");
    return raw;
  }

  // ══════════════ 命中检测 ══════════════

  /** header 里的 Cookie 字段。 */
  @Test public void findsCookieInHeaderObject() {
    Map<String, Object> raw = base();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("Cookie", "session=abc123; uid=42");
    header.put("User-Agent", "Mozilla/5.0");
    raw.put("header", header);

    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src(raw));
    assertEquals("应命中 1 处 Cookie", 1, hits.size());
    assertEquals("header.Cookie", hits.get(0).field);
    assertEquals(SensitiveScanner.Kind.CREDENTIAL_FIELD, hits.get(0).kind);
  }

  /** header 是 JSON 字符串形式时，靠文本规则兜住。 */
  @Test public void findsCookieInHeaderString() {
    Map<String, Object> raw = base();
    raw.put("header", "{\"Cookie\":\"session=abc123\"}");

    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src(raw));
    assertFalse("字符串形式的 Cookie 也应被找到", hits.isEmpty());
    assertEquals("header", hits.get(0).field);
  }

  /** Authorization 头。 */
  @Test public void findsAuthorization() {
    Map<String, Object> raw = base();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("Authorization", "Bearer eyJhbGciOi...");
    raw.put("header", header);
    assertEquals(1, SensitiveScanner.scan(src(raw)).size());
  }

  /** URL 查询串里的 token。 */
  @Test public void findsTokenInQuery() {
    Map<String, Object> raw = base();
    raw.put("loginUrl", "https://a.com/login?token=abc123def");
    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src(raw));
    assertEquals(1, hits.size());
    assertEquals(SensitiveScanner.Kind.CREDENTIAL_IN_QUERY, hits.get(0).kind);
    assertEquals("loginUrl", hits.get(0).field);
  }

  /** password 参数。 */
  @Test public void findsPasswordInQuery() {
    Map<String, Object> raw = base();
    raw.put("loginUrl", "https://a.com/login?user=x&password=hunter2");
    assertFalse(SensitiveScanner.scan(src(raw)).isEmpty());
  }

  /** 嵌套规则里也要能找到。 */
  @Test public void findsDeeplyNested() {
    Map<String, Object> raw = base();
    Map<String, Object> rule = new LinkedHashMap<>();
    Map<String, Object> inner = new LinkedHashMap<>();
    inner.put("token", "abc123");
    rule.put("sub", inner);
    raw.put("ruleSearch", rule);

    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src(raw));
    assertEquals(1, hits.size());
    assertEquals("ruleSearch.sub.token", hits.get(0).field);
  }

  // ══════════════ 不应命中的情况 ══════════════

  /** **关键**：{{key}} 是 legado 搜索占位符，不是凭据。 */
  @Test public void doesNotFlagLegadoKeyTemplate() {
    Map<String, Object> raw = base();
    raw.put("searchUrl", "https://a.com/s?key={{key}}&page={{page}}");
    assertTrue("{{key}} 不应被当成凭据，实际命中: " + SensitiveScanner.scan(src(raw)),
        SensitiveScanner.scan(src(raw)).isEmpty());
  }

  /** bookSourceName / bookSourceUrl 这些正常字段不应命中。 */
  @Test public void doesNotFlagNormalFields() {
    Map<String, Object> raw = base();
    raw.put("bookSourceGroup", "小说 书源");
    raw.put("bookSourceComment", "up_date: 2025-08-19");
    assertTrue(SensitiveScanner.scan(src(raw)).isEmpty());
  }

  /** 空 header 不算。 */
  @Test public void emptyHeaderIsNotAHit() {
    Map<String, Object> raw = base();
    raw.put("header", "");
    raw.put("loginUrl", "");
    assertTrue(SensitiveScanner.scan(src(raw)).isEmpty());
  }

  /** 空 map 形式的 header 也不算。 */
  @Test public void emptyHeaderMapIsNotAHit() {
    Map<String, Object> raw = base();
    raw.put("header", new LinkedHashMap<String, Object>());
    assertTrue(SensitiveScanner.scan(src(raw)).isEmpty());
  }

  /** 太短的值（不足 4 字符）不算凭据，避免 "k=1" 这种噪音。 */
  @Test public void shortQueryValueIsIgnored() {
    Map<String, Object> raw = base();
    raw.put("exploreUrl", "https://a.com/x?token=ab");
    assertTrue("过短的值不报", SensitiveScanner.scan(src(raw)).isEmpty());
  }

  // ══════════════ 脱敏副本 ══════════════

  /** 凭据字段的值被替换成占位符，字段名保留。 */
  @Test public void sanitizeReplacesCredentialValue() {
    Map<String, Object> raw = base();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("Cookie", "session=abc123");
    header.put("User-Agent", "Mozilla/5.0");
    raw.put("header", header);

    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    @SuppressWarnings("unchecked")
    Map<String, Object> outHeader = (Map<String, Object>) out.get("header");
    assertEquals("Cookie 值应被替换", SensitiveScanner.MASK, outHeader.get("Cookie"));
    assertEquals("非敏感字段应保留", "Mozilla/5.0", outHeader.get("User-Agent"));
    assertFalse("脱敏后不应残留原值",
        outHeader.get("Cookie").toString().contains("abc123"));
  }

  /** 查询串里的 token 被替换，其余参数保留。 */
  @Test public void sanitizeReplacesQueryCredential() {
    Map<String, Object> raw = base();
    raw.put("loginUrl", "https://a.com/login?token=abc123&from=web");
    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    String v = String.valueOf(out.get("loginUrl"));
    assertFalse("token 值不应残留", v.contains("abc123"));
    assertTrue("其余参数应保留，实际: " + v, v.contains("from=web"));
  }

  /** 脱敏后结构完整：非敏感字段一个不少。 */
  @Test public void sanitizeKeepsStructure() {
    Map<String, Object> raw = base();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("Cookie", "session=abc");
    raw.put("header", header);

    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    assertEquals("字段数量应一致", raw.size(), out.size());
    assertEquals("测试源", out.get("bookSourceName"));
    assertEquals("https://a.com", out.get("bookSourceUrl"));
    assertEquals("https://a.com/s?q={{key}}", out.get("searchUrl"));
    assertTrue("header 应保留", out.containsKey("header"));
  }

  /** **原数据绝不能被修改**。 */
  @Test public void sanitizeDoesNotMutateOriginal() {
    Map<String, Object> raw = base();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("Cookie", "session=abc123");
    raw.put("header", header);

    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    assertNotSame("应返回新 map", raw, out);
    @SuppressWarnings("unchecked")
    Map<String, Object> origHeader = (Map<String, Object>) raw.get("header");
    assertEquals("原 header 的 Cookie 不应被改",
        "session=abc123", origHeader.get("Cookie"));
  }

  /** 无命中时脱敏副本内容与原数据一致。 */
  @Test public void sanitizeCleanSourceIsNoop() {
    Map<String, Object> raw = base();
    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    assertEquals(raw.get("searchUrl"), out.get("searchUrl"));
    assertEquals(raw.get("bookSourceName"), out.get("bookSourceName"));
  }

  @Test public void sanitizeHandlesNull() {
    assertNotNull(SensitiveScanner.sanitize(null));
    assertTrue(SensitiveScanner.sanitize(null).isEmpty());
  }

  /** List 里的字符串也要被处理。 */
  @Test public void sanitizeHandlesLists() {
    Map<String, Object> raw = base();
    raw.put("exploreUrl", new ArrayList<Object>(Arrays.asList(
        "https://a.com/x?token=abc123", "https://a.com/y")));
    Map<String, Object> out = SensitiveScanner.sanitize(src(raw));
    @SuppressWarnings("unchecked")
    List<Object> list = (List<Object>) out.get("exploreUrl");
    assertFalse("list 里的 token 也要抹掉",
        String.valueOf(list.get(0)).contains("abc123"));
  }

  // ══════════════ 批量扫描 ══════════════

  @Test public void scanAllCountsAffectedSources() {
    List<SourceRecord> list = new ArrayList<>();

    Map<String, Object> clean = base();
    list.add(src(clean));

    Map<String, Object> dirty = base();
    Map<String, Object> h = new LinkedHashMap<>();
    h.put("Cookie", "session=abc123");
    dirty.put("header", h);
    list.add(src(dirty));

    SensitiveScanner.Summary s = SensitiveScanner.scanAll(list);
    assertEquals("应统计 1 条受影响", 1, s.affectedSources);
    assertEquals(1, s.totalHits);
    assertFalse(s.isEmpty());
    assertFalse("应有样例", s.samples.isEmpty());
  }

  @Test public void scanAllEmpty() {
    assertTrue(SensitiveScanner.scanAll(new ArrayList<SourceRecord>()).isEmpty());
    assertTrue(SensitiveScanner.scanAll(null).isEmpty());
  }

  /** 报告预览里不能出现原始凭据值。 */
  @Test public void hitPreviewDoesNotLeakValue() {
    Map<String, Object> raw = base();
    raw.put("loginUrl", "https://a.com/login?token=supersecret123");
    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src(raw));
    assertFalse(hits.isEmpty());
    for (SensitiveScanner.Hit h : hits) {
      assertFalse("预览不应泄露原值，实际: " + h.preview,
          h.preview.contains("supersecret123"));
    }
  }
}