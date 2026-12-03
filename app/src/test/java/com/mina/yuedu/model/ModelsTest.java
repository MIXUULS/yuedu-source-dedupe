package com.mina.yuedu.model;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 数据模型类的不变量测试。
 *
 * <p>这些类看起来只是 getter/setter，但它们承载了「数据完整性」的约定，
 * 违反约定的代价很大：
 * <ul>
 *   <li>{@link DedupeResult} 的计数必须自洽，否则界面统计与列表对不上</li>
 *   <li>{@link SourceRecord} 的 raw 必须不可变，否则去重期间有人改 map 会导致结果漂移</li>
 *   <li>{@link DuplicateGroup} 的 removed 必须只读，否则调用方能悄悄删掉记录</li>
 * </ul>
 */
public class ModelsTest {

  private static SourceRecord rec(int order, String name, String url) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    return new SourceRecord(order, name, url, raw);
  }

  // ══════════════ SourceRecord ══════════════

  /** raw 是只读视图：外部修改必须失败，防止去重中途被改。 */
  @Test public void rawIsUnmodifiable() {
    SourceRecord r = rec(0, "A", "https://a.com");
    try {
      r.getRaw().put("bookSourceName", "被改了");
      fail("raw 应该是只读的，否则去重期间数据会被悄悄改写");
    } catch (UnsupportedOperationException expected) {
      // ok
    }
    assertEquals("A", r.getName());
  }

  /** withOrder 换顺序号但共享同一个 raw，不复制 map（万级书源省内存的关键）。 */
  @Test public void withOrderSharesRawAndChangesOrder() {
    SourceRecord r = rec(5, "A", "https://a.com");
    SourceRecord moved = r.withOrder(99);

    assertEquals(99, moved.getOrder());
    assertEquals(5, r.getOrder());
    assertEquals("A", moved.getName());
    assertSame("应共享同一个 raw 实例（不复制 map）", r.getRaw(), moved.getRaw());
  }

  /** withName 改的是名字，且要同步写进 raw 里的 bookSourceName。 */
  @Test public void withNameUpdatesBothNameAndRaw() {
    SourceRecord r = rec(0, "旧名", "https://a.com");
    SourceRecord renamed = r.withName("新名");

    assertEquals("新名", renamed.getName());
    assertEquals("raw 里的 bookSourceName 也要同步，否则导出时用的是旧名",
        "新名", renamed.rawString("bookSourceName"));
    assertEquals("原对象不受影响", "旧名", r.getName());
  }

  /** ruleMap 取不到或类型不对时返回空 map，不返回 null（避免调用方 NPE）。 */
  @Test public void ruleMapReturnsEmptyWhenMissingOrWrongType() {
    SourceRecord r = rec(0, "A", "https://a.com");
    assertNotNull(r.ruleMap("ruleSearch"));
    assertTrue(r.ruleMap("ruleSearch").isEmpty());

    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("ruleSearch", "这是个字符串不是 map");
    SourceRecord weird = new SourceRecord(0, "B", "https://b.com", raw);
    assertTrue("类型不对也应返回空 map，而不是 ClassCastException",
        weird.ruleMap("ruleSearch").isEmpty());
  }

  /** ruleMap 正常取到 map。 */
  @Test public void ruleMapReturnsActualMap() {
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "class.list");
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("ruleSearch", ruleSearch);
    SourceRecord r = new SourceRecord(0, "A", "https://a.com", raw);

    assertEquals("class.list", r.ruleMap("ruleSearch").get("bookList"));
  }

  /** rawString 对缺失字段返回 null，对数字等非字符串返回其字符串形式。 */
  @Test public void rawStringHandlesMissingAndNonString() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("weight", 42);
    SourceRecord r = new SourceRecord(0, "A", "https://a.com", raw);

    assertNull(r.rawString("不存在"));
    assertEquals("42", r.rawString("weight"));
  }

  /** url 允许为 null（UrlRecovery 会从其他字段恢复）。 */
  @Test public void urlMayBeNull() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("searchUrl", "https://a.com/s?q={{key}}");
    SourceRecord r = new SourceRecord(0, "无地址", null, raw);
    assertNull(r.getUrl());
    assertNotNull("但 raw 应该在", r.getRaw());
  }

  // ══════════════ DuplicateGroup ══════════════

  /** removed 是只读视图。 */
  @Test public void duplicateGroupRemovedIsUnmodifiable() {
    DuplicateGroup g = new DuplicateGroup("https://a.com", "同 URL",
        rec(0, "保留", "https://a.com"),
        new ArrayList<>(Arrays.asList(rec(1, "删除1", "https://a.com"))));

    assertEquals(1, g.getRemoved().size());
    try {
      g.getRemoved().add(rec(2, "偷偷加", "https://a.com"));
      fail("removed 应该只读");
    } catch (UnsupportedOperationException expected) {
      // ok
    }
  }

  /** 构造后修改传入的 list 不影响 group（做了防御性拷贝）。 */
  @Test public void duplicateGroupCopiesInputList() {
    List<SourceRecord> input = new ArrayList<>();
    input.add(rec(1, "删除1", "https://a.com"));

    DuplicateGroup g = new DuplicateGroup("k", "r", rec(0, "保留", "https://a.com"), input);
    input.add(rec(2, "后又加的", "https://a.com"));

    assertEquals("构造时的快照不应受后续修改影响", 1, g.getRemoved().size());
  }

  // ══════════════ DedupeResult ══════════════

  /** getDuplicateCount 是所有组里 removed 的总和。 */
  @Test public void duplicateCountSumsAllGroups() {
    List<DuplicateGroup> groups = Arrays.asList(
        new DuplicateGroup("k1", "r1", rec(0, "Keep1", "https://a.com"),
            Arrays.asList(rec(1, "D1", "https://a.com"), rec(2, "D2", "https://a.com"))),
        new DuplicateGroup("k2", "r2", rec(3, "Keep2", "https://b.com"),
            Arrays.asList(rec(4, "D3", "https://b.com"))));

    DedupeResult r = new DedupeResult(5,
        Arrays.asList(rec(0, "Keep1", "https://a.com"), rec(3, "Keep2", "https://b.com")),
        groups, Collections.<InvalidSource>emptyList());

    assertEquals("2 + 1 = 3", 3, r.getDuplicateCount());
    assertEquals(5, r.getOriginalCount());
    assertEquals(2, r.getRetained().size());
  }

  /** 没有任何重复组时 duplicateCount 为 0，不能 NPE。 */
  @Test public void duplicateCountZeroWhenNoGroups() {
    DedupeResult r = new DedupeResult(1,
        Arrays.asList(rec(0, "A", "https://a.com")),
        Collections.<DuplicateGroup>emptyList(),
        Collections.<InvalidSource>emptyList());
    assertEquals(0, r.getDuplicateCount());
  }

  /** 三个列表都只读。 */
  @Test public void dedupeResultListsAreUnmodifiable() {
    DedupeResult r = new DedupeResult(1,
        Arrays.asList(rec(0, "A", "https://a.com")),
        Collections.<DuplicateGroup>emptyList(),
        Collections.<InvalidSource>emptyList());

    try {
      r.getRetained().add(rec(9, "X", "https://x.com"));
      fail("retained 应只读");
    } catch (UnsupportedOperationException expected) { /* ok */ }

    try {
      r.getDuplicateGroups().add(
          new DuplicateGroup("k", "r", rec(0, "A", "https://a.com"),
              Collections.<SourceRecord>emptyList()));
      fail("groups 应只读");
    } catch (UnsupportedOperationException expected) { /* ok */ }

    try {
      r.getInvalid().add(new InvalidSource(InvalidSource.Kind.EMPTY_URL, "x"));
      fail("invalid 应只读");
    } catch (UnsupportedOperationException expected) { /* ok */ }
  }

  /**
   * 核心不变量：原始数 = 保留数 + 重复数 + 无效数。
   *
   * <p>这个等式不成立就意味着界面上的统计数字自相矛盾
   * （用户会看到「100 原始 / 30 重复 / 80 保留」这种对不上的结果）。
   */
  @Test public void countsAreSelfConsistent() {
    List<SourceRecord> retained = Arrays.asList(
        rec(0, "A", "https://a.com"), rec(1, "B", "https://b.com"));
    List<DuplicateGroup> groups = Arrays.asList(
        new DuplicateGroup("k", "r", rec(0, "A", "https://a.com"),
            Arrays.asList(rec(2, "D1", "https://a.com"))));
    List<InvalidSource> invalid = Arrays.asList(
        new InvalidSource(InvalidSource.Kind.EMPTY_URL, "空地址"));

    DedupeResult r = new DedupeResult(4, retained, groups, invalid);

    assertEquals("原始数应等于 保留 + 重复 + 无效",
        r.getOriginalCount(),
        r.getRetained().size() + r.getDuplicateCount() + r.getInvalid().size());
  }

  // ══════════════ InvalidSource ══════════════

  /** 每种 Kind 都能正常构造，且 detail 原样保存。 */
  @Test public void invalidSourceHoldsKindAndDetail() {
    for (InvalidSource.Kind k : InvalidSource.Kind.values()) {
      InvalidSource s = new InvalidSource(k, "细节-" + k);
      assertEquals(k, s.getKind());
      assertEquals("细节-" + k, s.getDetail());
    }
  }

  /** Kind 枚举齐全，避免有人删掉某个值导致反序列化失败。 */
  @Test public void invalidSourceKindsAreComplete() {
    String[] expected = {
        "NOT_OBJECT", "MISSING_URL", "EMPTY_URL", "INVALID_URL",
        "NOT_JSON_ARRAY", "NETWORK_FAILURE", "NO_YCK_JSON", "EMPTY_SHELL"
    };
    assertEquals("Kind 数量变化需要同步检查持久化与界面文案",
        expected.length, InvalidSource.Kind.values().length);
    for (String name : expected) {
      assertNotNull("缺少 Kind: " + name, InvalidSource.Kind.valueOf(name));
    }
  }

  // ══════════════ DedupeMode ══════════════

  /** 每个模式都要有非空的 label 和 description（界面直接用它们展示）。 */
  @Test public void everyModeHasLabelAndDescription() {
    for (DedupeMode m : DedupeMode.values()) {
      assertNotNull(m + " 缺少 label", m.label());
      assertFalse(m + " 的 label 不应为空", m.label().trim().isEmpty());
      assertNotNull(m + " 缺少 description", m.description());
      assertFalse(m + " 的 description 不应为空", m.description().trim().isEmpty());
    }
  }

  /** 四种模式的 label 不能重复（否则界面上分不清）。 */
  @Test public void modeLabelsAreUnique() {
    java.util.Set<String> seen = new java.util.HashSet<>();
    for (DedupeMode m : DedupeMode.values()) {
      assertTrue("label 重复: " + m.label(), seen.add(m.label()));
    }
  }

  /** 模式数量固定为 4，新增/删除需同步界面与测试。 */
  @Test public void modeCountIsFour() {
    assertEquals(4, DedupeMode.values().length);
  }
}