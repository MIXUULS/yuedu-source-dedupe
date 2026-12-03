package com.mina.yuedu.check;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * 内容相似度判重测试。
 *
 * 算法移植自 Issue #1 用户提供的 htmlPython.sh。
 * 阈值与实测结论来自实际抓取（详见 HtmlSimilarity 类注释）。
 */
public class HtmlSimilarityTest {

  // ---------- 句子提取 ----------

  /** 只保留 ≥5 个连续汉字，短词被丢弃。 */
  @Test public void extractsOnlyLongChineseRuns() {
    Set<String> s = HtmlSimilarity.extractSentences(
        "<p>首页 登录 分类 玄幻小说排行榜 这是一段足够长的中文句子内容</p>");
    assertTrue("短词应被丢弃", s.stream().noneMatch(x -> x.equals("首页")));
    assertTrue("长句应保留", s.contains("这是一段足够长的中文句子内容"));
  }

  /** script / style 内容不参与比对。 */
  @Test public void ignoresScriptAndStyle() {
    Set<String> s = HtmlSimilarity.extractSentences(
        "<div>正文里的一段足够长的中文内容啊</div>"
            + "<script>var a='脚本里的中文内容不应该被统计进去';</script>"
            + "<style>.x{content:'样式里的中文也不该统计';}</style>");
    assertTrue(s.contains("正文里的一段足够长的中文内容啊"));
    assertTrue("脚本内容应被剔除",
        s.stream().noneMatch(x -> x.contains("脚本里的中文内容")));
    assertTrue("样式内容应被剔除",
        s.stream().noneMatch(x -> x.contains("样式里的中文也不该统计")));
  }

  /** 未闭合的 script 不能死循环，且剩余内容安全丢弃。 */
  @Test public void unclosedScriptDoesNotHang() {
    String html = "<div>可见的中文内容足够长度测试</div><script>var x=1;";
    Set<String> s = HtmlSimilarity.extractSentences(html);
    assertNotNull(s);
  }

  /** 防刷拦截页返回空集合，不参与比较。 */
  @Test public void detectsBlockedPages() {
    assertTrue(HtmlSimilarity.extractSentences(
        "<html><title>Just a moment...</title><body>Checking your browser</body></html>").isEmpty());
    assertTrue(HtmlSimilarity.extractSentences(
        "<html><body>DDoS protection by Cloudflare</body></html>").isEmpty());
  }

  /** 句块太少（<3）的页面视为样本不足。 */
  @Test public void tooFewSentencesIsUnusable() {
    HtmlSimilarity.Fingerprint fp = new HtmlSimilarity.Fingerprint(
        "https://a.com", new HashSet<>(Arrays.asList("只有一句话够长而已")));
    assertFalse("句块不足 3 条应判不可用", fp.usable());
  }

  /** 空输入安全。 */
  @Test public void emptyInputSafe() {
    assertTrue(HtmlSimilarity.extractSentences(null).isEmpty());
    assertTrue(HtmlSimilarity.extractSentences("").isEmpty());
    assertTrue(HtmlSimilarity.extractSentences("<html></html>").isEmpty());
  }

  // ---------- 重合率 ----------

  /** 完全相同应得 1.0。 */
  @Test public void identicalSetsOverlapFully() {
    Set<String> a = new HashSet<>(Arrays.asList("句子一足够长了", "句子二足够长了", "句子三足够长了"));
    assertEquals(1.0, HtmlSimilarity.overlap(a, a), 0.001);
  }

  /** 完全不同应得 0。 */
  @Test public void disjointSetsOverlapZero() {
    Set<String> a = new HashSet<>(Arrays.asList("甲站的句子内容很长", "甲站第二句也很长"));
    Set<String> b = new HashSet<>(Arrays.asList("乙站的句子内容很长", "乙站第二句也很长"));
    assertEquals(0.0, HtmlSimilarity.overlap(a, b), 0.001);
  }

  /** 小集合是大集合的子集时应得 1.0（含集关系）。 */
  @Test public void subsetOverlapIsOne() {
    Set<String> small = new HashSet<>(Arrays.asList("共同句子一很长的", "共同句子二很长的"));
    Set<String> large = new HashSet<>(Arrays.asList(
        "共同句子一很长的", "共同句子二很长的", "大站独有的第三句", "大站独有的第四句"));
    assertEquals("小集合被完全覆盖应为 1.0",
        1.0, HtmlSimilarity.overlap(small, large), 0.001);
  }

  /** 一半重合应为 0.5（以较小集合为分母）。 */
  @Test public void halfOverlapIsHalf() {
    Set<String> a = new HashSet<>(Arrays.asList("共同句子一很长的", "甲独有的句子内容"));
    Set<String> b = new HashSet<>(Arrays.asList("共同句子一很长的", "乙独有的句子内容"));
    assertEquals(0.5, HtmlSimilarity.overlap(a, b), 0.001);
  }

  @Test public void overlapWithEmptyIsZero() {
    Set<String> a = new HashSet<>(Arrays.asList("某个句子足够长呢"));
    assertEquals(0.0, HtmlSimilarity.overlap(a, new HashSet<String>()), 0.001);
    assertEquals(0.0, HtmlSimilarity.overlap(null, a), 0.001);
  }

  // ---------- 聚类 ----------

  private static HtmlSimilarity.Fingerprint fp(String url, String... sentences) {
    return new HtmlSimilarity.Fingerprint(url, new HashSet<>(Arrays.asList(sentences)));
  }

  /** 内容重合度高的两个站应聚成一组。 */
  @Test public void clustersSimilarSites() {
    List<HtmlSimilarity.Fingerprint> prints = new ArrayList<>();
    prints.add(fp("https://a.com", "这是A站和B站共有的一句", "第二句也是共有的内容", "第三句共有"));
    prints.add(fp("https://b.com", "这是A站和B站共有的一句", "第二句也是共有的内容", "第三句共有"));
    prints.add(fp("https://c.com", "C站完全不同的第一句", "C站完全不同的第二句", "C站不同第三句"));

    HtmlSimilarity.Clusters c = HtmlSimilarity.cluster(prints, 0.7);
    assertFalse("a 和 b 应成组", c.isEmpty());
    assertNotNull(c.groupOf("https://a.com"));
    assertEquals("同组", c.groupOf("https://a.com"), c.groupOf("https://b.com"));
    assertNull("c 不应在组里", c.groupOf("https://c.com"));
  }

  /** 全都不同时不产生任何组。 */
  @Test public void noClusterWhenAllDifferent() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "甲站第一句内容", "甲站第二句内容", "甲站第三句内容"),
        fp("https://b.com", "乙站第一句内容", "乙站第二句内容", "乙站第三句内容"));
    assertTrue(HtmlSimilarity.cluster(prints, 0.7).isEmpty());
  }

  /** 三个站两两相似应合并成一个组（并查集传递性）。 */
  @Test public void transitiveMerge() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "共同句子一", "共同句子二", "共同句子三"),
        fp("https://b.com", "共同句子一", "共同句子二", "共同句子三"),
        fp("https://c.com", "共同句子一", "共同句子二", "共同句子三"));
    HtmlSimilarity.Clusters c = HtmlSimilarity.cluster(prints, 0.7);
    assertEquals("三个站应合并为一组", 1, c.groups.size());
    assertEquals(3, c.groups.values().iterator().next().size());
  }

  /** 句块不足的站点被跳过，不影响其它站判定。 */
  @Test public void skipsUnusableFingerprints() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "共同的一句话内容", "共同的二句话内容", "共同的三句话内容"),
        fp("https://b.com", "共同的一句话内容", "共同的二句话内容", "共同的三句话内容"),
        fp("https://js-only.com", "只有一句"));
    HtmlSimilarity.Clusters c = HtmlSimilarity.cluster(prints, 0.7);
    assertNotNull(c.groupOf("https://a.com"));
    assertNull("句块不足的站不应进组", c.groupOf("https://js-only.com"));
  }

  /** 阈值调高后，部分重合的站不再成组。 */
  @Test public void thresholdIsRespected() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "共同句子一", "共同句子二", "甲独有的句子呀"),
        fp("https://b.com", "共同句子一", "共同句子二", "乙独有的句子呀"));
    // 重合 2/3 ≈ 0.67
    assertFalse("0.6 阈值应成组", HtmlSimilarity.cluster(prints, 0.6).isEmpty());
    assertTrue("0.8 阈值不应成组", HtmlSimilarity.cluster(prints, 0.8).isEmpty());
  }

  @Test public void clusterNullOrSingleSafe() {
    assertTrue(HtmlSimilarity.cluster(null, 0.7).isEmpty());
    assertTrue(HtmlSimilarity.cluster(
        Arrays.asList(fp("https://a.com", "一句", "二句", "三句")), 0.7).isEmpty());
  }

  // ---------- 默认阈值（Issue #1：用户实测 0.7 误判偏高） ----------

  /**
   * 默认阈值必须是 0.9。
   *
   * 首页的「畅销榜/分类导航/热门推荐」在不同站之间本来就高度雷同，
   * 0.7 会把无关站点判成同一套内容。宁可漏判也不要误判——
   * 漏判只是少合并几条，误判会删掉本来能用的书源。
   */
  @Test public void defaultThresholdIsStrict() {
    assertEquals("默认阈值应为 0.9", 0.9, HtmlSimilarity.DEFAULT_THRESHOLD, 0.0001);
  }

  /** 重合率 2/3 的两组，在默认阈值下**不应**成组。 */
  @Test public void partialOverlapNotClusteredByDefault() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "共同句子一", "共同句子二", "甲独有的句子呀"),
        fp("https://b.com", "共同句子一", "共同句子二", "乙独有的句子呀"));
    assertTrue("2/3 重合在默认阈值下不该成组",
        HtmlSimilarity.cluster(prints, HtmlSimilarity.DEFAULT_THRESHOLD).isEmpty());
  }

  /** 完全重合的两组，在默认阈值下仍应成组。 */
  @Test public void identicalContentStillClusteredByDefault() {
    List<HtmlSimilarity.Fingerprint> prints = Arrays.asList(
        fp("https://a.com", "完全相同的句子一", "完全相同的句子二", "完全相同的句子三"),
        fp("https://b.com", "完全相同的句子一", "完全相同的句子二", "完全相同的句子三"));
    assertFalse("完全重合应成组",
        HtmlSimilarity.cluster(prints, HtmlSimilarity.DEFAULT_THRESHOLD).isEmpty());
  }

  // ══════════════ 停放页/拦截页不能被当成「相似内容」 ══════════════

  /**
   * 域名过期后跳到停放商的出售页时，多个不同域名拿到的是同一份页面。
   * 如果不排除，「内容相似」会把它们聚成一组，进而建议用户合并两个无关的失效源。
   */
  @Test public void parkingPageIsNotTreatedAsContent() {
    String parking = "<html><head><title>example.com is for sale</title></head>"
        + "<body><h1>This domain is for sale</h1>"
        + "<p>某一个很长的中文句子用来凑够长度</p>"
        + "<p>第二个很长的中文句子也在这里</p>"
        + "<p>第三个很长的中文句子同样在这</p></body></html>";
    assertTrue("停放页不应提取出任何句子，实际: "
            + HtmlSimilarity.extractSentences(parking),
        HtmlSimilarity.extractSentences(parking).isEmpty());
  }

  /** 中文停放文案同样要被排除。 */
  @Test public void chineseParkingPageIsNotTreatedAsContent() {
    String parking = "<html><body><h1>此域名可出售</h1>"
        + "<p>某一个很长的中文句子用来凑够长度</p>"
        + "<p>第二个很长的中文句子也在这里</p></body></html>";
    assertTrue(HtmlSimilarity.extractSentences(parking).isEmpty());
  }

  /** 反诈拦截页也不能被当成内容。 */
  @Test public void antiFraudBlockPageIsNotTreatedAsContent() {
    String blocked = "<html><body><h1>该网站已被拦截</h1>"
        + "<p>国家反诈中心提示您注意资金安全</p>"
        + "<p>某一个很长的中文句子用来凑够长度</p></body></html>";
    assertTrue(HtmlSimilarity.extractSentences(blocked).isEmpty());
  }

  /**
   * 正常页面里只是提到「域名」等字眼，不能被误判成停放页。
   *
   * <p>这条是防止上面的过滤过宽：书源站正常文章里完全可能出现这些词。
   */
  @Test public void normalPageMentioningDomainWordsStillWorks() {
    String normal = "<html><body><h1>第103章 买书不是域名交易</h1>"
        + "<p>他走进书店买下那本很厚的书</p>"
        + "<p>窗外下起了很大的雨</p>"
        + "<p>她决定明天再去一次图书馆</p></body></html>";
    assertFalse("正常页面应能提取出句子，不能被停放页规则误杀",
        HtmlSimilarity.extractSentences(normal).isEmpty());
  }
}