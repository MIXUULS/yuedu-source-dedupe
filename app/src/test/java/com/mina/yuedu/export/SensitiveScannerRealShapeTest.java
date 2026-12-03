package com.mina.yuedu.export;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 针对真实书源形态的敏感字段扫描测试。
 *
 * <p>用真实数据摸出来的形态（2257 条自用书源统计）：
 * <ul>
 *   <li>header 100% 是 <b>JSON 字符串</b>，不是对象</li>
 *   <li>1171 条 header 非空，其中 431 条是空串 "{}"</li>
 *   <li>绝大多数只有 User-Agent，没有凭据</li>
 *   <li>335 条 loginUrl 非空</li>
 * </ul>
 *
 * <p>所以扫描器必须能处理「JSON 字符串形态的 header」，
 * 并且在「只有 User-Agent」时保持安静（大量误报会让用户忽略警告）。
 */
public class SensitiveScannerRealShapeTest {

  private static SourceRecord src(String name, Map<String, Object> raw) {
    return new SourceRecord(0, name, "https://a.com", raw);
  }

  /** 真实形态：header 是带 User-Agent 的 JSON 字符串，不应报。 */
  @Test public void userAgentOnlyHeaderIsClean() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "红甘泉");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("header", "{\"User-Agent\":\"Mozilla/5.0 (Windows NT 10.0; Win64; x64)\"}");
    raw.put("searchUrl", "https://a.com/s?q={{key}}");

    assertTrue("只有 UA 的 header 不该报警，实际: "
            + SensitiveScanner.scan(src("红甘泉", raw)),
        SensitiveScanner.scan(src("红甘泉", raw)).isEmpty());
  }

  /** 真实形态：header 是空串 JSON "{}"，不应报。 */
  @Test public void emptyJsonHeaderIsClean() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "空头");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("header", "{}");
    assertTrue(SensitiveScanner.scan(src("空头", raw)).isEmpty());
  }

  /** 真实形态：JSON 字符串 header 里带 Cookie，必须能抓到。 */
  @Test public void cookieInsideJsonStringHeaderIsFound() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "带Cookie");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("header", "{\"User-Agent\":\"Mozilla/5.0\",\"Cookie\":\"session=abc123def\"}");

    List<SensitiveScanner.Hit> hits = SensitiveScanner.scan(src("带Cookie", raw));
    assertFalse("JSON 字符串里的 Cookie 必须被抓到", hits.isEmpty());
    assertTrue("应标为文本型命中",
        hits.get(0).kind == SensitiveScanner.Kind.CREDENTIAL_IN_TEXT);
  }

  /** JSON 字符串 header 里带 Authorization。 */
  @Test public void authorizationInsideJsonStringHeaderIsFound() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "带Auth");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("header", "{\"Authorization\":\"Bearer eyJhbGciOiJIUzI1NiJ9\"}");
    assertFalse(SensitiveScanner.scan(src("带Auth", raw)).isEmpty());
  }

  /** 脱敏后 JSON 字符串 header 仍应是合法 JSON 结构（键还在）。 */
  @Test public void sanitizeKeepsJsonStringHeaderParseable() {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "带Cookie");
    raw.put("bookSourceUrl", "https://a.com");
    raw.put("header", "{\"User-Agent\":\"Mozilla/5.0\",\"Cookie\":\"session=abc123def\"}");

    Map<String, Object> out = SensitiveScanner.sanitize(src("带Cookie", raw));
    String h = String.valueOf(out.get("header"));
    assertFalse("凭据值不应残留", h.contains("abc123def"));
    assertTrue("User-Agent 应保留，实际: " + h, h.contains("Mozilla"));
    assertTrue("Cookie 键名应保留，实际: " + h, h.contains("Cookie"));
  }

  /**
   * 批量扫描在「绝大多数干净、极少数有问题」的真实分布下，
   * 受影响数应该是个位数，不能把 User-Agent 也算进去。
   */
  @Test public void realisticMixedBatchReportsOnlyRealCreds() {
    List<SourceRecord> list = new ArrayList<>();

    // 20 条只有 UA 的（模拟真实大多数）
    for (int i = 0; i < 20; i++) {
      Map<String, Object> raw = new LinkedHashMap<>();
      raw.put("bookSourceName", "源" + i);
      raw.put("bookSourceUrl", "https://s" + i + ".com");
      raw.put("header", "{\"User-Agent\":\"Mozilla/5.0\"}");
      raw.put("searchUrl", "https://s" + i + ".com/s?q={{key}}");
      list.add(src("源" + i, raw));
    }

    // 2 条真有凭据的
    for (int i = 0; i < 2; i++) {
      Map<String, Object> raw = new LinkedHashMap<>();
      raw.put("bookSourceName", "脏源" + i);
      raw.put("bookSourceUrl", "https://d" + i + ".com");
      raw.put("header", "{\"Cookie\":\"sid=secret" + i + "\"}");
      list.add(src("脏源" + i, raw));
    }

    SensitiveScanner.Summary s = SensitiveScanner.scanAll(list);
    assertEquals("只应报 2 条", 2, s.affectedSources);
    assertEquals("总命中 2 处", 2, s.totalHits);
  }

  /** 335 条 loginUrl 里典型的是空 JS 函数或配置钩子，不该被当成凭据。 */
  @Test public void typicalLoginUrlFormsAreNotCredentialLeaks() {
    String[] benign = {
        "function(){return true}",
        "() => {}",
        "https://a.com/login",
        "",
    };
    for (String v : benign) {
      Map<String, Object> raw = new LinkedHashMap<>();
      raw.put("bookSourceName", "x");
      raw.put("bookSourceUrl", "https://a.com");
      raw.put("loginUrl", v);
      assertTrue("不该报: " + v,
          SensitiveScanner.scan(src("x", raw)).isEmpty());
    }
  }
}