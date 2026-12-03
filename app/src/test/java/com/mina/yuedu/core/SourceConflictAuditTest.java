package com.mina.yuedu.core;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 字段冲突审计的测试。
 *
 * <p>重点是「只报告，不误报」：
 * <ul>
 *   <li>真冲突必须找到（同名不同站、同站多规则、字段类型异常、无搜索入口）</li>
 *   <li>正常书源不能报警（大量误报会让用户直接忽略整个功能）</li>
 * </ul>
 */
public class SourceConflictAuditTest {

  /** 造一条「结构完整、能搜能发现」的正常书源。 */
  private static SourceRecord good(int order, String name, String url) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    raw.put("searchUrl", url + "/s?q={{key}}");
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "class.list");
    ruleSearch.put("name", "tag.a@text");
    raw.put("ruleSearch", ruleSearch);
    return new SourceRecord(order, name, url, raw);
  }

  private static SourceRecord withRaw(int order, String name, String url, Map<String, Object> extra) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    raw.putAll(extra);
    return new SourceRecord(order, name, url, raw);
  }

  // ══════════════ 正常情况不能误报 ══════════════

  /** 结构完整的独立书源不应有任何冲突。 */
  @Test public void cleanSourcesHaveNoConflicts() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "甲站", "https://a.com"),
        good(1, "乙站", "https://b.com"),
        good(2, "丙站", "https://c.com")));

    assertTrue("正常书源不该报警，实际: " + r.conflicts, r.isEmpty());
    assertEquals(0, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
    assertEquals(0, r.count(SourceConflictAudit.Kind.SAME_URL_DIFFERENT_RULES));
    assertEquals(0, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
    assertEquals(0, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
  }

  /** 空输入返回空报告，不返回 null。 */
  @Test public void emptyInputReturnsEmptyReport() {
    assertNotNull(SourceConflictAudit.audit(null));
    assertTrue(SourceConflictAudit.audit(null).isEmpty());
    assertTrue(SourceConflictAudit.audit(new ArrayList<SourceRecord>()).isEmpty());
  }

  /** 同名同站的（真重复）不算冲突——那是去重的活。 */
  @Test public void sameNameSameUrlIsNotAConflict() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "番茄小说", "https://a.com"),
        good(1, "番茄小说", "https://a.com")));
    assertEquals("同名同站应由去重处理，审计不该重复报警",
        0, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
  }

  /** 只有 exploreUrl 的源能逛分类，算有入口，不该报 NO_SEARCH_ENTRY。 */
  @Test public void exploreOnlySourceIsNotAConflict() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("exploreUrl", "https://a.com/cats");
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "只有发现", "https://a.com", extra)));
    assertEquals(0, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
  }

  /** exploreUrl 是数组形式（新版 legado）也算有入口。 */
  @Test public void exploreUrlAsArrayCountsAsEntry() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("exploreUrl", Arrays.asList("{\"title\":\"分类\"}"));
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "数组发现", "https://a.com", extra)));
    assertEquals("数组形式的 exploreUrl 不应被当成缺失",
        0, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
  }

  // ══════════════ 同名不同站 ══════════════

  /** 同一个名字对应两个不同域名。 */
  @Test public void sameNameDifferentUrlIsReported() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "番茄小说", "https://a.com"),
        good(1, "番茄小说", "https://b.com")));

    assertEquals(1, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
    SourceConflictAudit.Conflict c = findByKind(r, SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL);
    assertNotNull(c);
    assertTrue("说明里应带上名称，实际: " + c.detail, c.detail.contains("番茄小说"));
    assertEquals("应列出两个涉及的书源", 2, c.sourceNames.size());
  }

  /** 名称带装饰符号和空格差异的，归一后视为同名。 */
  @Test public void nameNormalizationGroupsDecoratedVariants() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "📚番茄小说", "https://a.com"),
        good(1, "番茄 小说", "https://b.com")));

    assertEquals("装饰符号和空格的差异不应被当成不同名字",
        1, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
  }

  /** #身份标签不同但传输地址相同的，不算「不同 URL」。 */
  @Test public void identityTagIgnoredWhenComparingUrls() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "同名", "https://a.com#简体"),
        good(1, "同名", "https://a.com#繁体")));
    assertEquals("#标签不同但同站，不该报「不同地址」",
        0, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
  }

  /** URL 末尾斜杠差异不算不同地址。 */
  @Test public void trailingSlashIgnored() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "同名", "https://a.com"),
        good(1, "同名", "https://a.com/")));
    assertEquals(0, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
  }

  /** 名称为空的书源不参与同名判定（避免一堆空名互相当成冲突）。 */
  @Test public void emptyNamesAreSkipped() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "", "https://a.com"),
        good(1, "", "https://b.com")));
    assertEquals(0, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
  }

  // ══════════════ 同 URL 不同规则 ══════════════

  /** 同一地址、搜索规则不同。 */
  @Test public void sameUrlDifferentRulesIsReported() {
    Map<String, Object> rawA = new LinkedHashMap<>();
    rawA.put("bookSourceName", "版本A");
    rawA.put("bookSourceUrl", "https://a.com");
    rawA.put("searchUrl", "https://a.com/s?q={{key}}");
    Map<String, Object> ruleA = new LinkedHashMap<>();
    ruleA.put("bookList", "class.list-a");
    rawA.put("ruleSearch", ruleA);

    Map<String, Object> rawB = new LinkedHashMap<>();
    rawB.put("bookSourceName", "版本B");
    rawB.put("bookSourceUrl", "https://a.com");
    rawB.put("searchUrl", "https://a.com/s?q={{key}}");
    Map<String, Object> ruleB = new LinkedHashMap<>();
    ruleB.put("bookList", "class.list-b");
    rawB.put("ruleSearch", ruleB);

    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        new SourceRecord(0, "版本A", "https://a.com", rawA),
        new SourceRecord(1, "版本B", "https://a.com", rawB)));

    assertEquals(1, r.count(SourceConflictAudit.Kind.SAME_URL_DIFFERENT_RULES));
  }

  /** 同 URL 且规则完全相同的不报（那是纯重复）。 */
  @Test public void sameUrlSameRulesIsNotReported() {
    SourceConflictAudit.Report r = SourceConflictAudit.audit(Arrays.asList(
        good(0, "甲", "https://a.com"),
        good(1, "乙", "https://a.com")));
    assertEquals("规则相同就是纯重复，不该报「规则冲突」",
        0, r.count(SourceConflictAudit.Kind.SAME_URL_DIFFERENT_RULES));
  }

  // ══════════════ 规则字段类型异常 ══════════════

  /** ruleToc 写成字符串是异常。 */
  @Test public void ruleAsStringIsMalformed() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://a.com/s?q={{key}}");
    Map<String, Object> okRule = new LinkedHashMap<>();
    okRule.put("bookList", "class.list");
    extra.put("ruleSearch", okRule);
    extra.put("ruleToc", "class.chapter");   // 该是对象
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "类型错", "https://a.com", extra)));

    assertEquals(1, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
    SourceConflictAudit.Conflict c = findByKind(r, SourceConflictAudit.Kind.MALFORMED_RULE);
    assertNotNull(c);
    assertTrue("说明里应点出是哪个字段", c.detail.contains("ruleToc"));
  }

  /** ruleToc 写成数字也是异常。 */
  @Test public void ruleAsNumberIsMalformed() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("ruleToc", 123);
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "数字规则", "https://a.com", extra)));
    assertEquals(1, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
  }

  /** 空字符串规则视为「没写」，不算异常（真实书源里非常常见）。 */
  @Test public void emptyStringRuleIsNotMalformed() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://a.com/s?q={{key}}");
    extra.put("ruleExplore", "");
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "class.list");
    extra.put("ruleSearch", ruleSearch);

    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "空规则", "https://a.com", extra)));
    assertEquals("空字符串是「没写」不是「写错」",
        0, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
  }

  /** 空 map 规则不算异常。 */
  @Test public void emptyMapRuleIsNotMalformed() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://a.com/s?q={{key}}");
    extra.put("ruleExplore", new LinkedHashMap<String, Object>());
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "class.list");
    extra.put("ruleSearch", ruleSearch);

    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "空map", "https://a.com", extra)));
    assertEquals(0, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
  }

  // ══════════════ 无搜索入口 ══════════════

  /** 既无 searchUrl 也无 exploreUrl 的源报出来。 */
  @Test public void noSearchEntryIsReported() {
    Map<String, Object> extra = new LinkedHashMap<>();
    // 只有 bookSourceUrl，没有 searchUrl / exploreUrl
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "空壳", "https://a.com", extra)));

    assertEquals(1, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
    SourceConflictAudit.Conflict c = findByKind(r, SourceConflictAudit.Kind.NO_SEARCH_ENTRY);
    assertTrue("说明应解释后果", c.detail.contains("搜不到"));
  }

  /** 有 searchUrl 但没有 ruleSearch 的，也算没有可用搜索入口。 */
  @Test public void searchUrlWithoutRuleIsReported() {
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("searchUrl", "https://a.com/s?q={{key}}");
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "缺规则", "https://a.com", extra)));
    assertEquals("有地址没规则搜不出东西，应报",
        1, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
  }

  // ══════════════ 归一化工具 ══════════════

  @Test public void normNameStripsDecorationsAndSpaces() {
    assertEquals("番茄小说", SourceConflictAudit.normName("📚番茄 小说"));
    assertEquals("abc", SourceConflictAudit.normName("  ABC  "));
    assertEquals("", SourceConflictAudit.normName(null));
    assertEquals("", SourceConflictAudit.normName("   "));
  }

  @Test public void normUrlDropsIdentityAndTrailingSlash() {
    assertEquals("https://a.com/x", SourceConflictAudit.normUrl("https://a.com/x#简体"));
    assertEquals("https://a.com", SourceConflictAudit.normUrl("https://a.com///"));
    assertEquals("https://a.com", SourceConflictAudit.normUrl("HTTPS://A.COM"));
    assertEquals("", SourceConflictAudit.normUrl(null));
    assertEquals("", SourceConflictAudit.normUrl("   "));
  }

  // ══════════════ 混合场景 ══════════════

  /** 多种冲突同时存在时，各自都被统计到。 */
  @Test public void multipleConflictKindsCoexist() {
    List<SourceRecord> list = new ArrayList<>();

    // 1. 同名不同站
    list.add(good(0, "番茄小说", "https://a.com"));
    list.add(good(1, "番茄小说", "https://b.com"));

    // 2. 规则类型异常：只让 ruleToc 出问题，searchUrl 与 ruleSearch 保持完好，
    //    否则它同时会算「无搜索入口」，一条数据验证两件事、断言就说不清了
    Map<String, Object> bad = new LinkedHashMap<>();
    bad.put("searchUrl", "https://c.com/s?q={{key}}");
    Map<String, Object> okRule = new LinkedHashMap<>();
    okRule.put("bookList", "class.list");
    bad.put("ruleSearch", okRule);
    bad.put("ruleToc", "写成了字符串");   // 该是对象
    list.add(withRaw(2, "类型错", "https://c.com", bad));

    // 3. 无搜索入口（既无 searchUrl 也无 exploreUrl）
    list.add(withRaw(3, "空壳", "https://d.com", new LinkedHashMap<String, Object>()));

    // 4. 正常源
    list.add(good(4, "正常站", "https://e.com"));

    SourceConflictAudit.Report r = SourceConflictAudit.audit(list);

    assertEquals(1, r.count(SourceConflictAudit.Kind.SAME_NAME_DIFFERENT_URL));
    assertEquals(1, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
    assertEquals(1, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
    assertFalse(r.isEmpty());
    assertEquals("三类冲突共 3 条", 3, r.conflicts.size());
  }

  /**
   * 规则字段写坏导致取不到规则时，同时算「无可用搜索入口」——
   * 这是有意的：书源确实用不了，两个问题都该暴露给用户。
   */
  @Test public void malformedSearchRuleAlsoCountsAsNoEntry() {
    Map<String, Object> bad = new LinkedHashMap<>();
    bad.put("searchUrl", "https://a.com/s?q={{key}}");
    bad.put("ruleSearch", "写成了字符串");
    SourceConflictAudit.Report r = SourceConflictAudit.audit(
        Arrays.asList(withRaw(0, "双重问题", "https://a.com", bad)));

    assertEquals(1, r.count(SourceConflictAudit.Kind.MALFORMED_RULE));
    assertEquals("规则取不到就等于搜不了，两个问题都要报",
        1, r.count(SourceConflictAudit.Kind.NO_SEARCH_ENTRY));
  }

  private static SourceConflictAudit.Conflict findByKind(
      SourceConflictAudit.Report r, SourceConflictAudit.Kind k) {
    for (SourceConflictAudit.Conflict c : r.conflicts) {
      if (c.kind == k) return c;
    }
    return null;
  }
}