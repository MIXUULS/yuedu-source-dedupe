package com.mina.yuedu.core;

import com.mina.yuedu.check.SourceKind;
import com.mina.yuedu.model.DedupeMode;
import com.mina.yuedu.model.DedupeResult;
import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Issue #1 用户附件（bookSource_202612022303.json）的回归测试。
 *
 * 两个真实书源：
 * <pre>
 *   { "bookSourceName": "📂听小说APP", "bookSourceType": 0,
 *     "bookSourceUrl": "https://ts3.txs12.com" }
 *   { "bookSourceName": "🎬爱听短剧", "bookSourceType": 4,
 *     "bookSourceUrl": "APP短剧接口" }
 * </pre>
 *
 * 第二个书源的 bookSourceUrl 是标签文字，真实域名在 searchUrl 里
 * （同样是 ts3.txs12.com）。所以经过 UrlRecovery 降级后，两者 URL 相同、
 * 但类型不同（小说 vs 视频），当前去重逻辑会把它们合并掉。
 */
public class SameUrlDifferentTypeTest {

  private static SourceRecord novel() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "📂听小说APP");
    raw.put("bookSourceType", 0);
    raw.put("bookSourceUrl", "https://ts3.txs12.com");
    raw.put("searchUrl", "https://ts3.txs12.com/search/result?query={{key}}&language=zh_cn");
    raw.put("bookSourceGroup", "通常书源 📂");
    Map<String, Object> rs = new LinkedHashMap<>();
    rs.put("bookList", "body");
    rs.put("name", "h1");
    raw.put("ruleSearch", rs);
    return new SourceRecord(0, "📂听小说APP", "https://ts3.txs12.com", raw);
  }

  private static SourceRecord video() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "🎬爱听短剧");
    raw.put("bookSourceType", 4);
    raw.put("bookSourceUrl", "APP短剧接口");     // 标签文字，不是 URL
    raw.put("searchUrl", "https://ts3.txs12.com/playlet/search-video?keyword={{key}}");
    raw.put("bookSourceGroup", "影视频源 🎬");
    Map<String, Object> rs = new LinkedHashMap<>();
    rs.put("bookList", "body");
    rs.put("name", "h1");
    raw.put("ruleSearch", rs);
    return new SourceRecord(1, "🎬爱听短剧", "APP短剧接口", raw);
  }

  /** 两个书源应被识别为不同类型。 */
  @Test public void twoSourcesHaveDifferentKind() {
    assertEquals("小说源应判 NOVEL", SourceKind.NOVEL, SourceKind.of(novel()));
    assertEquals("视频源应判 VIDEO", SourceKind.VIDEO, SourceKind.of(video()));
  }

  /** 视频源的 URL 应能从 searchUrl 恢复到与小说源相同的主机。 */
  @Test public void videoUrlRecoversToSameHost() {
    String recovered = UrlRecovery.recover(video());
    assertNotNull("应能恢复", recovered);
    assertTrue("恢复后应指向 ts3.txs12.com，实际: " + recovered,
        recovered.contains("ts3.txs12.com"));
  }

  /**
   * 核心回归：URL 相同但类型不同，**不应**被合并。
   *
   * 这条测试在当前代码下会失败——这正是用户报的 bug。
   */
  @Test public void sameUrlDifferentTypeNotMerged() {
    List<SourceRecord> sources = Arrays.asList(novel(), video());
    DedupeResult r = DedupeEngine.run(sources, DedupeMode.STANDARD, false);

    assertEquals("两条都应保留，实际保留 " + r.getRetained().size()
            + " 条（重复 " + r.getDuplicateCount() + " 条）",
        2, r.getRetained().size());
    assertEquals("不应判为重复", 0, r.getDuplicateCount());
  }

  /** 同 URL 且同类型时，仍应正常去重（不能过度修复）。 */
  @Test public void sameUrlSameTypeStillMerged() {
    SourceRecord a = novel();
    // 复制一条同类型、同 URL 的
    Map<String, Object> raw = new LinkedHashMap<>(a.getRaw());
    raw.put("bookSourceName", "📂听小说APP-副本");
    SourceRecord b = new SourceRecord(2, "📂听小说APP-副本", a.getUrl(), raw);

    DedupeResult r = DedupeEngine.run(Arrays.asList(a, b), DedupeMode.STANDARD, false);
    assertEquals("同 URL 同类型应合并，保留 1 条", 1, r.getRetained().size());
    assertEquals("应判 1 条重复", 1, r.getDuplicateCount());
  }
}
