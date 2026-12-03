package com.mina.yuedu.core;

import com.mina.yuedu.model.SourceRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 书源字段冲突审计：找出去重之后「数据仍然不对劲」的源。
 *
 * <h3>为什么去重之后还要审计</h3>
 * 去重只解决「同一个站出现了多次」。但用户导入阅读后仍会遇到看着正常却用不了的书源，
 * 典型原因都不是重复：
 * <ul>
 *   <li><b>同名不同站</b>：两个都叫「番茄小说」，URL 完全不同。去重不会动它们，
 *       但导入后阅读里出现两个同名源，用户不知道该用哪个</li>
 *   <li><b>同站多份规则</b>：同一 URL 有多条书源，但搜索规则不一样（一条能用一条废）。
 *       标准模式下 URL 相同会被去重，但如果 #身份标签不同就会保留两条</li>
 *   <li><b>字段类型异常</b>：{@code ruleSearch} 应该是对象却写成字符串，
 *       阅读加载时会静默失效</li>
 *   <li><b>关键字段缺失</b>：没有 searchUrl 也没有 exploreUrl，导入后什么也搜不到</li>
 * </ul>
 *
 * <h3>只提示，不改数据</h3>
 * 同名多站、同站多版本往往是有意保留的（用户可能就想都留着）。
 * 自动合并会误删，所以这里只产出报告，交由用户判断。
 */
public final class SourceConflictAudit {

  /** 冲突类型。 */
  public enum Kind {
    /** 名称相同但 URL 不同。 */
    SAME_NAME_DIFFERENT_URL,
    /** URL 相同但规则不同（标准模式本应去重，能留下来说明身份标签不同）。 */
    SAME_URL_DIFFERENT_RULES,
    /** 规则字段类型不对（该是对象却写成字符串等）。 */
    MALFORMED_RULE,
    /** 既没有 searchUrl 也没有 exploreUrl，导入后搜不到东西。 */
    NO_SEARCH_ENTRY,
  }

  /** 一处冲突。 */
  public static final class Conflict {
    public final Kind kind;
    /** 涉及的书源名，便于用户定位。 */
    public final List<String> sourceNames;
    /** 说明，直接可以显示给用户。 */
    public final String detail;

    Conflict(Kind kind, List<String> sourceNames, String detail) {
      this.kind = kind;
      this.sourceNames = sourceNames;
      this.detail = detail;
    }

    @Override public String toString() {
      return kind + " · " + detail;
    }
  }

  /** 审计结果。 */
  public static final class Report {
    public final List<Conflict> conflicts;
    /** 按类型统计，便于概览。 */
    public final Map<Kind, Integer> countByKind;

    Report(List<Conflict> conflicts, Map<Kind, Integer> countByKind) {
      this.conflicts = conflicts;
      this.countByKind = countByKind;
    }

    public boolean isEmpty() { return conflicts.isEmpty(); }

    public int count(Kind k) {
      Integer n = countByKind.get(k);
      return n == null ? 0 : n;
    }
  }

  /** 需要检查类型的规则字段：这些在 legado 里都应该是对象。 */
  private static final String[] RULE_OBJECT_FIELDS = {
      "ruleSearch", "ruleExplore", "ruleBookInfo", "ruleToc", "ruleContent",
  };

  private SourceConflictAudit() {}

  /**
   * 审计一组书源。
   *
   * @param sources 通常是去重后保留的源
   * @return 报告；输入为空时返回空报告（不返回 null）
   */
  public static Report audit(List<SourceRecord> sources) {
    List<Conflict> out = new ArrayList<>();
    Map<Kind, Integer> counts = new LinkedHashMap<>();
    for (Kind k : Kind.values()) counts.put(k, 0);
    if (sources == null || sources.isEmpty()) return new Report(out, counts);

    checkSameNameDifferentUrl(sources, out, counts);
    checkSameUrlDifferentRules(sources, out, counts);
    checkMalformedRules(sources, out, counts);
    checkNoSearchEntry(sources, out, counts);

    return new Report(out, counts);
  }

  // ══════════════ 同名不同站 ══════════════

  private static void checkSameNameDifferentUrl(List<SourceRecord> sources,
                                                List<Conflict> out,
                                                Map<Kind, Integer> counts) {
    // 名称归一后分组：忽略大小写、首尾空白和装饰符号的差异
    Map<String, List<SourceRecord>> byName = new LinkedHashMap<>();
    for (SourceRecord s : sources) {
      String n = normName(s.getName());
      if (n.isEmpty()) continue;
      List<SourceRecord> list = byName.computeIfAbsent(n, k -> new ArrayList<SourceRecord>());
      list.add(s);
    }

    for (Map.Entry<String, List<SourceRecord>> e : byName.entrySet()) {
      List<SourceRecord> group = e.getValue();
      if (group.size() < 2) continue;

      // 检查这些同名源的 URL 是否真的都不一样
      Set<String> urls = new LinkedHashSet<>();
      for (SourceRecord s : group) {
        String u = normUrl(s.getUrl());
        if (!u.isEmpty()) urls.add(u);
      }
      if (urls.size() < 2) continue;   // 同名同站，那是真重复，去重会处理

      List<String> names = new ArrayList<>();
      for (SourceRecord s : group) names.add(s.getName() + " → " + s.getUrl());
      out.add(new Conflict(Kind.SAME_NAME_DIFFERENT_URL, names,
          "「" + e.getKey() + "」有 " + urls.size() + " 个不同地址，导入后会出现同名源"));
      counts.put(Kind.SAME_NAME_DIFFERENT_URL,
          counts.get(Kind.SAME_NAME_DIFFERENT_URL) + 1);
    }
  }

  // ══════════════ 同 URL 不同规则 ══════════════

  private static void checkSameUrlDifferentRules(List<SourceRecord> sources,
                                                 List<Conflict> out,
                                                 Map<Kind, Integer> counts) {
    Map<String, List<SourceRecord>> byUrl = new LinkedHashMap<>();
    for (SourceRecord s : sources) {
      String u = normUrl(s.getUrl());
      if (u.isEmpty()) continue;
      List<SourceRecord> list = byUrl.computeIfAbsent(u, k -> new ArrayList<SourceRecord>());
      list.add(s);
    }

    for (Map.Entry<String, List<SourceRecord>> e : byUrl.entrySet()) {
      List<SourceRecord> group = e.getValue();
      if (group.size() < 2) continue;

      // 比较搜索规则：不同则说明是同站的多个规则版本
      Set<String> ruleShapes = new LinkedHashSet<>();
      for (SourceRecord s : group) ruleShapes.add(shape(ruleOf(s, "ruleSearch")));
      if (ruleShapes.size() < 2) continue;

      List<String> names = new ArrayList<>();
      for (SourceRecord s : group) names.add(s.getName());
      out.add(new Conflict(Kind.SAME_URL_DIFFERENT_RULES, names,
          e.getKey() + " 有 " + group.size() + " 条规则不同的书源，其中可能只有一条能用"));
      counts.put(Kind.SAME_URL_DIFFERENT_RULES,
          counts.get(Kind.SAME_URL_DIFFERENT_RULES) + 1);
    }
  }

  // ══════════════ 规则字段类型异常 ══════════════

  private static void checkMalformedRules(List<SourceRecord> sources,
                                          List<Conflict> out,
                                          Map<Kind, Integer> counts) {
    for (SourceRecord s : sources) {
      if (s.getRaw() == null) continue;
      List<String> bad = new ArrayList<>();
      for (String field : RULE_OBJECT_FIELDS) {
        Object v = s.getRaw().get(field);
        if (v == null) continue;
        // 空串 / 空对象视为「没写」，不算异常
        if (v instanceof String && ((String) v).trim().isEmpty()) continue;
        if (v instanceof Map) continue;
        // 其他类型（字符串、数字、数组）都是异常
        bad.add(field + " 是 " + v.getClass().getSimpleName());
      }
      if (bad.isEmpty()) continue;

      List<String> names = new ArrayList<>();
      names.add(s.getName());
      out.add(new Conflict(Kind.MALFORMED_RULE, names,
          "「" + s.getName() + "」的 " + TextKit.join("、", bad)
              + "，阅读加载时会静默失效"));
      counts.put(Kind.MALFORMED_RULE, counts.get(Kind.MALFORMED_RULE) + 1);
    }
  }

  // ══════════════ 无搜索入口 ══════════════

  private static void checkNoSearchEntry(List<SourceRecord> sources,
                                         List<Conflict> out,
                                         Map<Kind, Integer> counts) {
    for (SourceRecord s : sources) {
      if (s.getRaw() == null) continue;
      boolean hasSearch = notBlank(stringOf(s.getRaw().get("searchUrl")));
      boolean hasExplore = notBlank(exploreStringOf(s.getRaw().get("exploreUrl")));
      boolean hasRuleSearch = !isEmptyRule(ruleOf(s, "ruleSearch"));
      // 有 searchUrl + ruleSearch 才算真能搜；只有 exploreUrl 至少能逛分类
      if ((hasSearch && hasRuleSearch) || hasExplore) continue;

      List<String> names = new ArrayList<>();
      names.add(s.getName());
      out.add(new Conflict(Kind.NO_SEARCH_ENTRY, names,
          "「" + s.getName() + "」没有可用的搜索或发现入口，导入后搜不到任何书"));
      counts.put(Kind.NO_SEARCH_ENTRY, counts.get(Kind.NO_SEARCH_ENTRY) + 1);
    }
  }

  // ══════════════ 工具 ══════════════

  /** 名称归一：去掉装饰符号与空白，转小写，用于判断「是不是同一个名字」。 */
  static String normName(String name) {
    if (name == null) return "";
    String cleaned = NameCleaner.clean(name);
    if (cleaned == null) return "";
    return cleaned.toLowerCase(Locale.ROOT).replaceAll("[\\s\\u3000]+", "");
  }

  /** URL 归一：去掉 #身份标签后比较（同站不同身份标签不算不同站）。 */
  static String normUrl(String url) {
    if (url == null) return "";
    String t = url.trim();
    if (t.isEmpty()) return "";
    int hash = t.indexOf('#');
    if (hash >= 0) t = t.substring(0, hash);
    // 去掉末尾斜杠，让 a.com 与 a.com/ 算同一个
    while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
    return t.toLowerCase(Locale.ROOT);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> ruleOf(SourceRecord s, String key) {
    if (s.getRaw() == null) return null;
    Object v = s.getRaw().get(key);
    return v instanceof Map ? (Map<String, Object>) v : null;
  }

  /** 把规则 map 压成一个可比较的形状串（排序后的键值对）。 */
  private static String shape(Map<String, Object> rule) {
    if (rule == null) return "";
    List<String> parts = new ArrayList<>();
    for (Map.Entry<String, Object> e : rule.entrySet()) {
      if (e.getValue() == null) continue;
      parts.add(e.getKey() + "=" + String.valueOf(e.getValue()).trim());
    }
    java.util.Collections.sort(parts);
    return TextKit.join("\u0001", parts);
  }

  private static boolean isEmptyRule(Map<String, Object> rule) {
    return rule == null || rule.isEmpty();
  }

  private static String stringOf(Object v) {
    return v == null ? null : String.valueOf(v);
  }

  /**
   * exploreUrl 既可能是字符串，也可能是数组（新版 legado）。
   * 数组形式下只要非空就算有发现入口。
   */
  private static String exploreStringOf(Object v) {
    if (v == null) return null;
    if (v instanceof List) {
      return ((List<?>) v).isEmpty() ? "" : "non-empty-list";
    }
    return String.valueOf(v);
  }

  private static boolean notBlank(String s) {
    return s != null && !s.trim().isEmpty();
  }
}