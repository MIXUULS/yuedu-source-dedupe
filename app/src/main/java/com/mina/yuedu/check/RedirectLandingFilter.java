package com.mina.yuedu.check;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 判断重定向的最终落点是不是「停放页 / 注册商页 / 反诈拦截页」。
 *
 * <h3>为什么需要</h3>
 * 书源里有些 {@code bookSourceUrl} 是已失效的域名，会跳转到域名注册商的停放页，
 * 或者被反诈中心劫持。这些落点跟书源毫无关系，却因为「多个失效域名最终落点相同」
 * 被 {@link RedirectCluster} 误判为同一个站，进而错误合并。
 *
 * <h3>识别策略</h3>
 * <ol>
 *   <li>主机名黑名单：已知停放商域名</li>
 *   <li>中文强特征：停放/拦截页的固定文案，出现在正文任何位置都算</li>
 *   <li>英文停放文案：只在标题/h1/h2 里算。正文里出现 "buy this domain"
 *       可能只是普通内容，全文本匹配会误判</li>
 * </ol>
 *
 * <h3>踩过的坑</h3>
 * <ul>
 *   <li>可见文本归一化必须「替换后二次合并空白」：连续替换各插入一个空格，
 *       会留下双空格，导致 {@code domain is for sale} 这类正则匹配不上</li>
 *   <li>英文停放文案不能全文本匹配：正文里的普通句子会误命中</li>
 * </ul>
 */
final class RedirectLandingFilter {

  /**
   * 已知域名停放/交易商及其常见落点、DNS 服务域名。
   *
   * 这里不把 GoDaddy、Namecheap 这类注册商根域名加入黑名单：
   * 我们要拦的是它们实际提供停放页的独立服务域名，避免把正常跳转到注册商帮助页
   * 的书源误判成停放页。列表同时保留少量历史服务域名，因为旧书源仍可能重定向到
   * 这些地址，且它们出现在公开的停放服务名服务器研究样本中。
   */
  private static final String[] PARKING_DOMAINS = {
      "sedo.com", "sedoparking.com",
      "hugedomains.com",
      "dan.com", "afternic.com",
      "bodis.com",
      "parkingcrew.net",
      "above.com", "abovedomains.com",
      "domainmarket.com", "domain-is-4-sale-at-domainmarket.com",
      "cashparking.com",
      "dsredirection.com", "dsredirect.com", "dsredirects.com",
      "fabulous.com",
      "internettraffic.com", "domainnamesales.com",
      "ztomy.com", "fastpark.net", "rookdns.com",
      "voodoo.com", "domainapps.com", "trafficz.com", "pql.net",
      "putoppose.net", "parked.com",
      "name-services.com", "smartname.com", "namefind.com",
      "domain.io", "park.do", "parktons.com",
      "domainprofi.de", "domainist.com", "sonexo.com", "sonexo.eu",
      "undeveloped.com", "domainhasexpired.com"
  };

  /** 注释与脚本/样式：这些内容用户看不到，不参与判断。 */
  private static final Pattern NON_CONTENT = Pattern.compile(
      "<!--.*?-->|<(script|style)\\b[^>]*>.*?</\\1\\s*>",
      Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  /** 标题类标签。英文停放文案只在这些标签里判定。 */
  private static final Pattern HEADING = Pattern.compile(
      "<(title|h1|h2)\\b[^>]*>(.*?)</\\1\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  private static final Pattern TAG = Pattern.compile("<[^>]*>");

  /** HTML 实体形式的空格，先替换成真正的空格。 */
  private static final Pattern ENTITY_SPACE = Pattern.compile(
      "&nbsp;|&#160;|&#xa0;|&ensp;|&emsp;", Pattern.CASE_INSENSITIVE);

  /** 任意空白（含不可见字符）统一成一个空格。必须在实体替换之后跑。 */
  private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u00a0\\u3000]+");

  /**
   * 英文停放文案。只在标题里判定，避免正文误命中。
   *
   * 实际停放页的写法并不统一：既有 "This domain is parked"，
   * 也有 "Domain for sale"、"This domain has expired" 和 "This website is for sale"。
   * 把这些变体集中在标题规则里，能覆盖真实落地页，同时不把书源正文里的普通句子
   * 当成停放页。
   */
  private static final Pattern SALE_NOTICE = Pattern.compile(
      "\\b(?:"
          + "(?:this\\s+)?domain(?:\\s+name)?\\s+"
          + "(?:is\\s+)?(?:for sale|parked|available for purchase|has expired|expired)"
          + "|(?:this\\s+)?website\\s+(?:is\\s+)?for sale"
          + "|buy this (?:domain|website)"
          + "|domain\\s+may\\s+be\\s+for sale(?:\\s+by\\s+its\\s+owner)?"
          + "|domain\\s+for sale"
          + ")\\b");

  private RedirectLandingFilter() {}

  /** 主机名是否属于已知停放商（含子域名）。 */
  static boolean isParkingHost(String host) {
    if (host == null) return false;
    String normalized = host.trim().toLowerCase(Locale.ROOT);
    if (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
    if (normalized.isEmpty()) return false;
    for (String domain : PARKING_DOMAINS) {
      if (normalized.equals(domain) || normalized.endsWith("." + domain)) return true;
    }
    return false;
  }

  /**
   * HTML 片段是否属于停放页/拦截页。
   *
   * @param prefix 页面开头的 HTML（不需要完整文档）
   */
  static boolean isParkingOrBlockedHtml(String prefix) {
    if (prefix == null || prefix.isEmpty()) return false;

    String visible = visibleText(prefix);

    // 1. 中文强特征：这些完整短语在正常站点里几乎不会出现，全文本匹配安全
    if (hasChineseNotice(visible)) return true;

    // 2. 反诈提示：必须同时出现「反诈中心」和**明确的拦截动作**。
    //
    // 不能用「域名」「网址」「风险」这类泛词做上下文条件：
    // 「国家反诈中心发布安全提示」配上一句"买书不是域名交易"就会被误判
    // （Codex 的测试里正好有这个用例）。只认「拦截 / 阻止 / 停止访问」
    // 这类明确表示页面被封的词。
    String window = visible.length() > 512 ? visible.substring(0, 512) : visible;
    if ((window.contains("国家反诈中心") || window.contains("反诈中心"))
        && (window.contains("拦截") || window.contains("阻止")
            || window.contains("停止访问") || window.contains("无法访问"))) {
      return true;
    }

    // 3. 标题里的英文停放文案（TITLE / H1 / H2）
    Matcher headings = HEADING.matcher(NON_CONTENT.matcher(prefix).replaceAll(""));
    while (headings.find()) {
      String heading = visibleText(headings.group(2));
      if (heading.isEmpty()) continue;
      if (SALE_NOTICE.matcher(heading).find()) return true;
      if (hasChineseNotice(heading)) return true;
      if (heading.equals("国家反诈中心")) return true;
    }
    return false;
  }

  /** 停放/拦截页的中文固定文案。 */
  private static boolean hasChineseNotice(String text) {
    return text.contains("此域名可出售") || text.contains("此域名出售")
        || text.contains("此域名正在出售") || text.contains("该域名正在出售")
        || text.contains("本域名正在出售") || text.contains("域名正在出售")
        || text.contains("该域名出售")
        || text.contains("域名可出售") || text.contains("域名出售")
        || text.contains("域名已过期") || text.contains("域名已到期")
        || text.contains("该网站已被拦截") || text.contains("该网址已被拦截")
        || text.contains("您访问的网站已被拦截") || text.contains("网站已被拦截");
  }

  /**
   * 提取可见文本：去掉注释/脚本/样式与标签，实体空格转空格，
   * 再把连续空白合并成一个空格。
   *
   * 注意必须「先替换实体、再合并空白」：如果一次性用 replaceAll(" ")，
   * 相邻两次替换各自插入一个空格，会留下双空格，
   * 使得 "domain is for sale" 这类正则匹配不上。
   */
  private static String visibleText(String html) {
    String s = NON_CONTENT.matcher(html).replaceAll(" ");
    s = TAG.matcher(s).replaceAll(" ");
    s = ENTITY_SPACE.matcher(s).replaceAll(" ");
    s = WHITESPACE.matcher(s).replaceAll(" ");
    return s.trim().toLowerCase(Locale.ROOT);
  }
}
