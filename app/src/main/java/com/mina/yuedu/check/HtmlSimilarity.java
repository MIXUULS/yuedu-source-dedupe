package com.mina.yuedu.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.TreeSet;

/**
 * 内容相似度判重：抓首页正文，比较「长中文句子集合」的重合度。
 *
 * <h3>解决什么问题</h3>
 * {@link RedirectProbe} 靠「最终域名相同」判同站，抓不到这种情况：
 * 两个完全不同的域名、没有重定向关系，但打开后是**同一套内容**
 * （镜像站换了域名、同一批人批量部署的多站）。
 *
 * <h3>算法（移植自 Issue #1 用户提供的 htmlPython.sh）</h3>
 * <pre>
 *   1. 抓首页 HTML
 *   2. 去掉 script / style / 标签，只留文字
 *   3. 提取所有「≥5 个连续汉字」的片段，去重成集合
 *   4. 两个站取交集大小 / 较小集合大小 = 重合率
 *   5. ≥ 阈值（默认 0.7）视为同一套内容
 * </pre>
 * 用「长中文句子」而不是全文本，是因为短词（「首页」「登录」「分类」）
 * 每个站都有，会把所有站都判成相似；只有成句的中文才具备区分度。
 *
 * <h3>实测</h3>
 * <pre>
 *   纵横 vs 17K（不同站）：重合率 0.7%  → 正确判为不相似
 *   起点 / 晋江：提取到 0 个句块    → 内容靠 JS 渲染，无法判断，跳过
 * </pre>
 *
 * <h3>已知局限</h3>
 * 内容靠 JavaScript 渲染的站在这里拿不到文字，会被跳过。这是硬限制：
 * 不执行 JS 就拿不到真实内容，而执行 JS 代价太大且不可控。
 */
public final class HtmlSimilarity {

  /**
   * 默认重合率阈值。
   *
   * 定 0.9 而不是更低的 0.7：首页里「畅销榜」「分类导航」「热门推荐」
   * 这类内容在不同站之间本来就高度雷同，阈值太低会把无关站点判成同一套。
   * 用户实测反馈也是 0.7 误判偏高（Issue #1）。
   * 宁可漏判也不要误判——漏判只是少合并几条，误判会删掉本来能用的书源。
   */
  public static final double DEFAULT_THRESHOLD = 0.9;
  /** 句子最短汉字数。低于这个长度没有区分度。 */
  public static final int MIN_SENTENCE = 5;
  /** 一个页面至少要有这么多句块才参与比较，否则样本太少容易误判。 */
  public static final int MIN_SENTENCES = 3;

  /** 防刷 / 拦截页特征，命中就当抓取失败，不参与比较。 */
  private static final String[] BLOCK_SIGNS = {
      "Just a moment...", "Attention Required!", "enable JavaScript",
      "DDoS protection by Cloudflare", "503 Service Temporarily Unavailable",
  };

  /** 一个站点的内容指纹。 */
  public static final class Fingerprint {
    public final String url;
    public final Set<String> sentences;

    public Fingerprint(String url, Set<String> sentences) {
      this.url = url;
      this.sentences = sentences;
    }

    public boolean usable() {
      return sentences != null && sentences.size() >= MIN_SENTENCES;
    }
  }

  /** 相似分组结果：组 id → 该组的 URL 列表。 */
  public static final class Clusters {
    public final Map<String, List<String>> groups;

    Clusters(Map<String, List<String>> groups) { this.groups = groups; }

    public boolean isEmpty() { return groups.isEmpty(); }

    /** 某个 URL 属于哪一组；不在任何组里返回 null。 */
    public String groupOf(String url) {
      for (Map.Entry<String, List<String>> e : groups.entrySet()) {
        if (e.getValue().contains(url)) return e.getKey();
      }
      return null;
    }
  }

  private HtmlSimilarity() {}

  /**
   * 从 HTML 提取「长中文句子」集合。
   *
   * @param html       页面原文
   * @param minSentence 最短汉字数
   * @return 去重后的句子集合；页面不可用时返回空集合
   */
  public static Set<String> extractSentences(String html, int minSentence) {
    if (html == null || html.isEmpty()) return new HashSet<>();
    for (String sign : BLOCK_SIGNS) {
      if (html.contains(sign)) return new HashSet<>();
    }
    // 停放页/拦截页也要排除：域名过期后多个不同域名都会跳到同一家停放商的页面，
    // 内容完全一样，会被误判成「同一套内容」。这与重定向检测里
    // RedirectLandingFilter 拦截的是同一类页面，这里直接复用同一套判定，
    // 避免两处规则各自演化后不一致。
    if (RedirectLandingFilter.isParkingOrBlockedHtml(html)) return new HashSet<>();
    // 去脚本与样式（用状态机而非正则，避免回溯爆炸）
    String text = stripTagsAndScripts(html);
    return scanChineseRuns(text, Math.max(1, minSentence));
  }

  public static Set<String> extractSentences(String html) {
    return extractSentences(html, MIN_SENTENCE);
  }

  /**
   * 去掉 script/style 块和所有 HTML 标签，保留文字。
   *
   * 手写状态机而不是正则：HTML 里的 {@code <script>} 内容可能极大，
   * 正则 {@code <script.*?</script>} 在病态输入上会回溯到超时。
   */
  static String stripTagsAndScripts(String html) {
    StringBuilder out = new StringBuilder(html.length() / 2);
    int i = 0;
    int n = html.length();
    while (i < n) {
      char c = html.charAt(i);
      if (c != '<') {
        out.append(c);
        i++;
        continue;
      }
      // 判断是不是 script / style 开始标签
      String lower = safeLowerPrefix(html, i, 8);
      if (lower.startsWith("<script") || lower.startsWith("<style")) {
        String closetag = lower.startsWith("<script") ? "</script" : "</style";
        int close = indexOfIgnoreCase(html, closetag, i);
        if (close < 0) break;              // 没闭合就丢掉剩余部分
        int gt = html.indexOf('>', close);
        i = gt < 0 ? n : gt + 1;
        continue;
      }
      // 普通标签：跳到 '>' 之后
      int gt = html.indexOf('>', i);
      if (gt < 0) break;
      out.append(' ');
      i = gt + 1;
    }
    return out.toString();
  }

  private static String safeLowerPrefix(String s, int from, int maxLen) {
    int end = Math.min(s.length(), from + maxLen);
    return s.substring(from, end).toLowerCase(Locale.ROOT);
  }

  private static int indexOfIgnoreCase(String haystack, String needleLower, int from) {
    int n = haystack.length();
    int m = needleLower.length();
    for (int i = from; i + m <= n; i++) {
      boolean ok = true;
      for (int j = 0; j < m; j++) {
        char a = Character.toLowerCase(haystack.charAt(i + j));
        if (a != needleLower.charAt(j)) { ok = false; break; }
      }
      if (ok) return i;
    }
    return -1;
  }

  /** 扫描连续汉字片段，长度达标的收集起来。 */
  static Set<String> scanChineseRuns(String text, int minLen) {
    Set<String> out = new HashSet<>();
    if (text == null) return out;
    int n = text.length();
    int start = -1;
    for (int i = 0; i <= n; i++) {
      boolean han = i < n && isChinese(text.charAt(i));
      if (han) {
        if (start < 0) start = i;
      } else if (start >= 0) {
        if (i - start >= minLen) out.add(text.substring(start, i));
        start = -1;
      }
    }
    return out;
  }

  /** CJK 统一表意文字基本区。 */
  private static boolean isChinese(char c) {
    return c >= '\u4e00' && c <= '\u9fa5';
  }

  /**
   * 计算两个指纹的重合率。
   *
   * 用「交集 / 较小集合」而不是 Jaccard：一个站首页可能有大量导航文字，
   * 另一个站只有正文，Jaccard 会被稀释；用较小集合做分母能抓住
   * 「小站是大站的子集」这种情况。
   */
  public static double overlap(Set<String> a, Set<String> b) {
    if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0d;
    Set<String> small = a.size() <= b.size() ? a : b;
    Set<String> large = a.size() <= b.size() ? b : a;
    int inter = 0;
    for (String s : small) if (large.contains(s)) inter++;
    return (double) inter / small.size();
  }

  /**
   * 把指纹聚成相似组（并查集）。
   *
   * @param prints    各站指纹
   * @param threshold 重合率阈值
   * @return 多于一个成员的组；没有相似对时返回空
   */
  public static Clusters cluster(List<Fingerprint> prints, double threshold) {
    Map<String, List<String>> empty = new LinkedHashMap<>();
    if (prints == null || prints.size() < 2) return new Clusters(empty);

    List<Fingerprint> usable = new ArrayList<>();
    for (Fingerprint p : prints) if (p != null && p.usable()) usable.add(p);
    if (usable.size() < 2) return new Clusters(empty);

    int n = usable.size();
    int[] parent = new int[n];
    for (int i = 0; i < n; i++) parent[i] = i;

    for (int i = 0; i < n; i++) {
      for (int j = i + 1; j < n; j++) {
        double r = overlap(usable.get(i).sentences, usable.get(j).sentences);
        if (r >= threshold) union(parent, i, j);
      }
    }

    Map<Integer, List<String>> byRoot = new LinkedHashMap<>();
    for (int i = 0; i < n; i++) {
      int root = find(parent, i);
      List<String> list = byRoot.get(root);
      if (list == null) { list = new ArrayList<>(); byRoot.put(root, list); }
      list.add(usable.get(i).url);
    }

    Map<String, List<String>> groups = new LinkedHashMap<>();
    int idx = 1;
    for (List<String> members : byRoot.values()) {
      if (members.size() > 1) groups.put("相似内容组 " + idx++, members);
    }
    return new Clusters(groups);
  }

  private static int find(int[] parent, int i) {
    while (parent[i] != i) {
      parent[i] = parent[parent[i]];
      i = parent[i];
    }
    return i;
  }

  private static void union(int[] parent, int i, int j) {
    int ri = find(parent, i);
    int rj = find(parent, j);
    if (ri != rj) parent[ri] = rj;
  }
}
