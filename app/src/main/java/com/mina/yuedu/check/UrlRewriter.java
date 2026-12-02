package com.mina.yuedu.check;

import com.mina.yuedu.model.SourceRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把「旧域名」批量改写为「新域名」——重定向修复。
 *
 * <h3>为什么需要它</h3>
 * {@link RedirectProbe} 只能告诉你「A 站跳到了 B 站」。但书源里不只有
 * {@code bookSourceUrl}，规则字段（{@code searchUrl}、{@code ruleSearch}、
 * {@code exploreUrl} 等）里也硬编码着旧域名。只改 URL 不改规则，书源还是坏
 * 的；而规则是嵌套的 JSON，手动改根本不可能。
 *
 * <h3>做法</h3>
 * 递归遍历书源的所有字符串值，把旧域名整体替换成新域名。
 * 只替换「域名」这一级，不碰路径——因为镜像站通常路径结构一致。
 *
 * <h3>安全性</h3>
 * <ul>
 *   <li>只在「整个字符串里出现该域名」时才改，避免误伤恰好包含同样字母的其它域名</li>
 *   <li>替换后会记录改了哪些字段，供界面展示</li>
 *   <li>不改 {@code bookSourceName}（那是用户起的名字，可能只是碰巧含域名）</li>
 * </ul>
 */
public final class UrlRewriter {

  /** 改写结果。 */
  public static final class Rewrite {
    public final Map<String, Object> patched;
    /** 实际被改动的字段名，供界面展示。 */
    public final List<String> changedFields;

    Rewrite(Map<String, Object> patched, List<String> changedFields) {
      this.patched = patched;
      this.changedFields = changedFields;
    }

    public boolean changed() { return !changedFields.isEmpty(); }
  }

  private UrlRewriter() {}

  /**
   * 按 hostMap（旧主机 → 新主机）改写一条书源的所有字符串字段。
   *
   * @param source  原书源
   * @param hostMap 旧主机（含 scheme，如 {@code https://a.com}）→ 新主机
   * @return 改写结果；无可改时 changedFields 为空
   */
  public static Rewrite rewrite(SourceRecord source, Map<String, String> hostMap) {
    Map<String, Object> out = new LinkedHashMap<>();
    List<String> changed = new ArrayList<>();
    if (source == null || source.getRaw() == null || hostMap == null || hostMap.isEmpty()) {
      return new Rewrite(source == null ? out : new LinkedHashMap<>(source.getRaw()), changed);
    }

    // 长的先替换：避免 a.com 先被替换后 b.a.com 匹配不上
    List<String> keys = new ArrayList<>(hostMap.keySet());
    keys.sort((a, b) -> Integer.compare(b.length(), a.length()));

    for (Map.Entry<String, Object> e : source.getRaw().entrySet()) {
      String field = e.getKey();
      // bookSourceName 是用户起的名字，不参与改写
      if ("bookSourceName".equals(field)) {
        out.put(field, e.getValue());
        continue;
      }
      Object v = e.getValue();
      Object nv = rewriteValue(v, keys, hostMap);
      out.put(field, nv);
      if (!eq(v, nv)) changed.add(field);
    }

    // 名字是用户起的，原样保留；URL 用改写后的值（raw 里已经有）
    out.put("bookSourceName", source.getName());

    return new Rewrite(out, changed);
  }

  /** 递归处理字符串 / List / Map。 */
  @SuppressWarnings("unchecked")
  private static Object rewriteValue(Object v, List<String> keys, Map<String, String> hostMap) {
    if (v instanceof String) {
      return rewriteString((String) v, keys, hostMap);
    }
    if (v instanceof List) {
      List<Object> list = new ArrayList<>();
      boolean any = false;
      for (Object o : (List<Object>) v) {
        Object n = rewriteValue(o, keys, hostMap);
        if (!eq(o, n)) any = true;
        list.add(n);
      }
      return any ? list : v;
    }
    if (v instanceof Map) {
      Map<String, Object> m = new LinkedHashMap<>();
      boolean any = false;
      for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
        Object n = rewriteValue(e.getValue(), keys, hostMap);
        if (!eq(e.getValue(), n)) any = true;
        m.put(e.getKey(), n);
      }
      return any ? m : v;
    }
    return v;
  }

  /**
   * 在一个字符串里替换旧主机。
   *
   * 只做「整段主机」替换：要求匹配处前后不是主机名字符，
   * 这样 {@code https://a.com} 不会误伤 {@code https://xna.com}。
   */
  static String rewriteString(String s, List<String> keys, Map<String, String> hostMap) {
    if (s == null || s.isEmpty()) return s;
    String cur = s;
    for (String oldHost : keys) {
      if (oldHost == null || oldHost.isEmpty()) continue;
      String newHost = hostMap.get(oldHost);
      if (newHost == null || newHost.isEmpty() || newHost.equals(oldHost)) continue;
      cur = replaceHostBoundary(cur, oldHost, newHost);
    }
    return cur;
  }

  /** 带边界检查的替换，避免 a.com 命中 xna.com。 */
  private static String replaceHostBoundary(String src, String oldHost, String newHost) {
    StringBuilder sb = new StringBuilder(src.length());
    int from = 0;
    while (true) {
      int idx = src.indexOf(oldHost, from);
      if (idx < 0) { sb.append(src, from, src.length()); break; }

      int end = idx + oldHost.length();
      boolean leftOk = idx == 0 || !isHostChar(src.charAt(idx - 1));
      boolean rightOk = end >= src.length() || !isHostChar(src.charAt(end));

      if (leftOk && rightOk) {
        sb.append(src, from, idx).append(newHost);
        from = end;
      } else {
        // 不是完整主机，原样保留这个字符继续找
        sb.append(src, from, idx + 1);
        from = idx + 1;
      }
    }
    return sb.toString();
  }

  /** 主机名的合法字符：字母、数字、点、连字符。 */
  private static boolean isHostChar(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9') || c == '.' || c == '-';
  }

  private static boolean eq(Object a, Object b) {
    return a == b || (a != null && a.equals(b));
  }

  /**
   * 从 RedirectCluster 的分组生成「旧主机 → 新主机」映射。
   *
   * 直接用分组自带的 hostMapping（探测时已经记下每个旧主机跳到哪），
   * 比按「保留项」推断更准确——同一组里可能有多个不同落点。
   */
  public static Map<String, String> hostMapFrom(List<RedirectCluster.Group> groups) {
    Map<String, String> map = new LinkedHashMap<>();
    if (groups == null) return map;
    for (RedirectCluster.Group g : groups) {
      if (g == null) continue;
      if (g.hostMapping != null && !g.hostMapping.isEmpty()) {
        for (Map.Entry<String, String> e : g.hostMapping.entrySet()) {
          String from = normalizeHost(e.getKey());
          String to = normalizeHost(e.getValue());
          if (from != null && to != null && !from.equals(to)) map.put(from, to);
        }
        continue;
      }
      // 兜底：分组没带映射时，按「保留项」当目标
      if (g.members == null || g.members.size() < 2) continue;
      SourceRecord keep = RedirectCluster.pickBestInGroup(g.members);
      if (keep == null || keep.getUrl() == null) continue;
      String target = normalizeHost(keep.getUrl());
      if (target == null) continue;
      for (SourceRecord s : g.members) {
        if (s == null || s.getUrl() == null) continue;
        String h = normalizeHost(s.getUrl());
        if (h == null || h.equals(target)) continue;
        map.put(h, target);
      }
    }
    return map;
  }

  /** 取 {@code scheme://host}，去掉路径与末尾斜杠。 */
  public static String normalizeHost(String url) {
    if (url == null) return null;
    String u = url.trim();
    int schemeEnd = u.indexOf("://");
    if (schemeEnd < 0) return null;
    String scheme = u.substring(0, schemeEnd);
    if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
    String rest = u.substring(schemeEnd + 3);
    int cut = rest.length();
    for (int i = 0; i < rest.length(); i++) {
      char c = rest.charAt(i);
      if (c == '/' || c == '?' || c == '#') { cut = i; break; }
    }
    String host = rest.substring(0, cut).trim();
    if (host.isEmpty()) return null;
    return scheme.toLowerCase(java.util.Locale.ROOT) + "://" + host.toLowerCase(java.util.Locale.ROOT);
  }
}
