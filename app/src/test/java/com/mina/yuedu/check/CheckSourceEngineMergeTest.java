package com.mina.yuedu.check;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * 同域校验结果合并的测试。
 *
 * <p>{@code mergeByDomain} 是「合并同域校验结果」功能的核心：
 * 同一台服务器的多个书源，各自可能在不同步骤成功/失败，
 * 把它们的成功步骤取并集，能看出「这个站到底行不行」，
 * 而不是被某一条规则写得烂的书源带偏。
 *
 * <p>{@link CheckSourceEngine#checkAll} 本身依赖真实网络（五步 HTTP 探测），
 * 没有注入式改造就测不了；这里只测不依赖网络的纯逻辑部分。
 */
public class CheckSourceEngineMergeTest {

  private static SourceRecord src(String name, String url) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    raw.put("searchUrl", url + "/s?q={{key}}");
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "body");
    raw.put("ruleSearch", ruleSearch);
    return new SourceRecord(0, name, url, raw);
  }

  private static CheckSourceResult result(SourceRecord source,
                                          CheckSourceResult.Status status,
                                          String... succeededSteps) {
    Set<String> steps = new LinkedHashSet<>(Arrays.asList(succeededSteps));
    return new CheckSourceResult(source, status, Collections.<String>emptyList(),
        status.name(), 100L, SourceKind.NOVEL, steps);
  }

  // ══════════════ 基本分组 ══════════════

  /** 同主机的多个书源归到一组。 */
  @Test public void groupsByHost() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.SUCCESS, "搜索"),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.FAILED),
        result(src("丙", "https://b.com/x"), CheckSourceResult.Status.SUCCESS, "搜索"));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);

    assertEquals("应分成 2 个域", 2, merged.size());
    assertEquals("a.com 应含 2 条", 2, merged.get("a.com").sources.size());
    assertEquals("b.com 应含 1 条", 1, merged.get("b.com").sources.size());
  }

  /** www 前缀归一：www.a.com 与 a.com 是同一域。 */
  @Test public void wwwPrefixIsNormalized() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.SUCCESS),
        result(src("乙", "https://www.a.com/y"), CheckSourceResult.Status.SUCCESS));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);

    assertEquals("www 应被归一，只留一个域", 1, merged.size());
    assertTrue(merged.containsKey("a.com"));
    assertEquals(2, merged.get("a.com").sources.size());
  }

  /** 主机名大小写归一。 */
  @Test public void hostCaseIsNormalized() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://A.COM/x"), CheckSourceResult.Status.SUCCESS),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.SUCCESS));

    assertEquals(1, CheckSourceEngine.mergeByDomain(results).size());
  }

  /** 不同端口仍算同一域（合并看的是服务器，不是端口）。 */
  @Test public void portDoesNotSplitDomain() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com:8443/x"), CheckSourceResult.Status.SUCCESS),
        result(src("乙", "https://a.com:9090/y"), CheckSourceResult.Status.SUCCESS));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);
    assertEquals(1, merged.size());
    assertEquals("a.com", merged.keySet().iterator().next());
  }

  /** 不同子域算不同域（只归一 www）。 */
  @Test public void subdomainsAreSeparate() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://m.a.com/x"), CheckSourceResult.Status.SUCCESS),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.SUCCESS));

    assertEquals("m.a.com 与 a.com 应算两个域",
        2, CheckSourceEngine.mergeByDomain(results).size());
  }

  // ══════════════ SKIPPED 的排除 ══════════════

  /** SKIPPED 的校验结果不参与合并（它们没被真正校验过）。 */
  @Test public void skippedResultsAreExcluded() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.SUCCESS, "搜索"),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.SKIPPED),
        result(src("丙", "https://skip.com/z"), CheckSourceResult.Status.SKIPPED));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);

    assertEquals("a.com 只应有 1 条", 1, merged.get("a.com").sources.size());
    assertNull("整域都 SKIPPED 的不该出现", merged.get("skip.com"));
  }

  // ══════════════ 成功步骤并集 ══════════════

  /** 同域多个源的成功步骤取并集。 */
  @Test public void succeededStepsAreUnioned() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.FAILED, "搜索"),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.FAILED, "搜索", "详情"),
        result(src("丙", "https://a.com/z"), CheckSourceResult.Status.FAILED, "目录"));

    CheckSourceEngine.MergeResult m = CheckSourceEngine.mergeByDomain(results).get("a.com");

    assertEquals("三条都失败，但并集里应有 3 个步骤",
        new LinkedHashSet<>(Arrays.asList("搜索", "详情", "目录")),
        m.mergedSucceededSteps);
  }

  /** 某个源全部失败时，它贡献空集合，不影响其它源的并集。 */
  @Test public void allFailedSourceContributesNothing() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.SUCCESS, "搜索", "详情"),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.FAILED));

    CheckSourceEngine.MergeResult m = CheckSourceEngine.mergeByDomain(results).get("a.com");
    assertEquals(2, m.mergedSucceededSteps.size());
    assertTrue(m.mergedSucceededSteps.contains("搜索"));
  }

  /** 完全没有任何步骤成功的域，并集为空集（不是 null）。 */
  @Test public void emptyUnionIsEmptySetNotNull() {
    List<CheckSourceResult> results = Collections.singletonList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.FAILED));

    CheckSourceEngine.MergeResult m = CheckSourceEngine.mergeByDomain(results).get("a.com");
    assertNotNull("应是空集合而不是 null", m.mergedSucceededSteps);
    assertTrue(m.mergedSucceededSteps.isEmpty());
  }

  /** 重复的步骤只保留一次。 */
  @Test public void duplicateStepsCollapse() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/x"), CheckSourceResult.Status.SUCCESS, "搜索", "详情"),
        result(src("乙", "https://a.com/y"), CheckSourceResult.Status.SUCCESS, "搜索", "详情"));

    assertEquals("重复步骤应合并成一", 2,
        CheckSourceEngine.mergeByDomain(results).get("a.com").mergedSucceededSteps.size());
  }

  // ══════════════ 边界 ══════════════

  /** 空输入返回空 map，不返回 null。 */
  @Test public void emptyInputReturnsEmptyMap() {
    assertNotNull(CheckSourceEngine.mergeByDomain(new ArrayList<CheckSourceResult>()));
    assertTrue(CheckSourceEngine.mergeByDomain(new ArrayList<CheckSourceResult>()).isEmpty());
  }

  /** MergeResult 的 domain 字段与实际 key 一致。 */
  @Test public void mergeResultDomainMatchesKey() {
    List<CheckSourceResult> results = Collections.singletonList(
        result(src("甲", "https://www.a.com/x"), CheckSourceResult.Status.SUCCESS, "搜索"));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);
    for (Map.Entry<String, CheckSourceEngine.MergeResult> e : merged.entrySet()) {
      assertEquals("key 与 domain 字段应一致", e.getKey(), e.getValue().domain);
    }
  }

  /** 分组保持插入顺序（LinkedHashMap），界面顺序稳定。 */
  @Test public void groupingPreservesOrder() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://c.com/x"), CheckSourceResult.Status.SUCCESS),
        result(src("乙", "https://a.com/x"), CheckSourceResult.Status.SUCCESS),
        result(src("丙", "https://b.com/x"), CheckSourceResult.Status.SUCCESS));

    List<String> keys = new ArrayList<>(CheckSourceEngine.mergeByDomain(results).keySet());
    assertEquals("应按首次出现顺序", Arrays.asList("c.com", "a.com", "b.com"), keys);
  }

  /** URL 无法解析时不崩，退化成用原始串当 key。 */
  @Test public void malformedUrlFallsBackGracefully() {
    List<CheckSourceResult> results = Collections.singletonList(
        result(src("坏地址", "not a url"), CheckSourceResult.Status.FAILED));

    Map<String, CheckSourceEngine.MergeResult> merged =
        CheckSourceEngine.mergeByDomain(results);
    assertEquals("不该崩，应退化成 1 组", 1, merged.size());
  }

  /** 所有源的步骤总数守恒：并集大小不会超过各源步骤之和。 */
  @Test public void unionNeverExceedsSumOfSteps() {
    List<CheckSourceResult> results = Arrays.asList(
        result(src("甲", "https://a.com/1"), CheckSourceResult.Status.FAILED, "搜索"),
        result(src("乙", "https://a.com/2"), CheckSourceResult.Status.FAILED, "详情", "目录"),
        result(src("丙", "https://a.com/3"), CheckSourceResult.Status.FAILED, "正文"));

    CheckSourceEngine.MergeResult m = CheckSourceEngine.mergeByDomain(results).get("a.com");
    int sum = 0;
    for (CheckSourceResult r : m.sources) sum += r.succeededSteps.size();
    assertTrue("并集大小不该超过各源步骤之和",
        m.mergedSucceededSteps.size() <= sum);
    assertEquals(4, m.mergedSucceededSteps.size());
  }
}