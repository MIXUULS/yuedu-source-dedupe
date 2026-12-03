package com.mina.yuedu.network;

import com.mina.yuedu.model.InvalidSource;
import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/**
 * 书源 JSON 解析的回归测试。
 *
 * <p>这里处理的都是「真实网络响应的脏数据」：BOM、JSONP 前缀、页面尾部残留的
 * 无关 `]`、单个对象而非数组、被包在 {data:[...]} 里等等。
 * 任何一条处理错了，用户看到的就是「导入几百条结果只剩几条」。
 */
public class SourceParserTest {

  // ══════════════ 基本解析 ══════════════

  @Test public void parsesPlainArray() {
    String json = "[{\"bookSourceName\":\"A\",\"bookSourceUrl\":\"https://a.com\"},"
        + "{\"bookSourceName\":\"B\",\"bookSourceUrl\":\"https://b.com\"}]";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);

    assertEquals("应解析出 2 条", 2, r.getRecords().size());
    assertEquals(0, r.getInvalid().size());
    assertEquals("A", r.getRecords().get(0).getName());
    assertEquals("https://b.com", r.getRecords().get(1).getUrl());
  }

  /** order 从传入的 start 开始递增，用于分批导入时避免顺序号撞车。 */
  @Test public void orderStartsAtGivenOffset() {
    String json = "[{\"bookSourceName\":\"A\"},{\"bookSourceName\":\"B\"}]";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 100);
    assertEquals(100, r.getRecords().get(0).getOrder());
    assertEquals(101, r.getRecords().get(1).getOrder());
  }

  /** 单个对象也能被当成一条书源处理。 */
  @Test public void acceptsSingleObject() {
    String json = "{\"bookSourceName\":\"单条\",\"bookSourceUrl\":\"https://a.com\"}";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);
    assertEquals(1, r.getRecords().size());
    assertEquals("单条", r.getRecords().get(0).getName());
  }

  /** 包在 {data:[...]} 里的接口响应。 */
  @Test public void unwrapsDataField() {
    String json = "{\"data\":[{\"bookSourceName\":\"A\"}]}";
    assertEquals(1, SourceParser.parseArray(json, 0).getRecords().size());
  }

  @Test public void unwrapsListField() {
    String json = "{\"list\":[{\"bookSourceName\":\"A\"}]}";
    assertEquals(1, SourceParser.parseArray(json, 0).getRecords().size());
  }

  @Test public void unwrapsSourcesField() {
    String json = "{\"sources\":[{\"bookSourceName\":\"A\"}]}";
    assertEquals(1, SourceParser.parseArray(json, 0).getRecords().size());
  }

  // ══════════════ 脏数据清洗 ══════════════

  /** BOM 必须被剥掉，否则解析直接失败。 */
  @Test public void stripsBom() {
    String json = "\uFEFF[{\"bookSourceName\":\"A\"}]";
    assertEquals(1, SourceParser.parseArray(json, 0).getRecords().size());
  }

  /** JSONP 前缀 )]}' 必须被剥掉。 */
  @Test public void stripsJsonpPrefix() {
    String json = ")]}'\n[{\"bookSourceName\":\"A\"}]";
    assertEquals(1, SourceParser.parseArray(json, 0).getRecords().size());
  }

  /**
   * 数组后面跟着无关文本时必须只取数组部分。
   *
   * 这是修过的真实 bug：之前用 lastIndexOf(']') 截取，页面尾部只要再出现一个 ]
   * 就会把后面的日志/脚本文本一起截进来，导致整份 JSON 解析失败。
   */
  @Test public void stopsAtMatchingBracketNotLastBracket() {
    String json = "[{\"bookSourceName\":\"A\"}]\n<script>var a=[1,2];</script>";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);
    assertEquals("尾部残留的 [1,2] 不应影响解析", 1, r.getRecords().size());
    assertEquals(0, r.getInvalid().size());
  }

  /** 字符串字面量里的括号不能被当成结构括号。 */
  @Test public void ignoresBracketsInsideStrings() {
    String json = "[{\"bookSourceName\":\"A]\",\"bookSourceUrl\":\"https://a.com/[x]\"}]";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);
    assertEquals(1, r.getRecords().size());
    assertEquals("A]", r.getRecords().get(0).getName());
  }

  /** 转义引号不能让扫描器提前结束字符串。 */
  @Test public void handlesEscapedQuotes() {
    String json = "[{\"bookSourceName\":\"A\\\"B\\\"C\"}]";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);
    assertEquals(1, r.getRecords().size());
    assertTrue("应保留转义引号内容，实际: " + r.getRecords().get(0).getName(),
        r.getRecords().get(0).getName().contains("B"));
  }

  /** 数组里混入非对象元素时，只把该条记为非法，其余照常解析。 */
  @Test public void nonObjectElementBecomesInvalid() {
    String json = "[{\"bookSourceName\":\"A\"},\"oops\",123]";
    SourceParser.ParseResult r = SourceParser.parseArray(json, 0);
    assertEquals("有效项应保留", 1, r.getRecords().size());
    assertEquals("两个非对象元素应各记一条非法", 2, r.getInvalid().size());
    assertEquals(InvalidSource.Kind.NOT_OBJECT, r.getInvalid().get(0).getKind());
  }

  // ══════════════ 失败路径 ══════════════

  @Test public void notJsonBecomesInvalid() {
    SourceParser.ParseResult r = SourceParser.parseArray("<html>404</html>", 0);
    assertEquals(0, r.getRecords().size());
    assertEquals(1, r.getInvalid().size());
    assertEquals(InvalidSource.Kind.NOT_JSON_ARRAY, r.getInvalid().get(0).getKind());
  }

  @Test public void arrayOfScalarsBecomesInvalidRoot() {
    SourceParser.ParseResult r = SourceParser.parseArray("[1,2,3]", 0);
    assertTrue("标量数组没有书源，应全部记非法", r.getRecords().isEmpty());
    assertFalse(r.getInvalid().isEmpty());
  }

  @Test public void objectWithoutSourceFieldsBecomesInvalid() {
    SourceParser.ParseResult r = SourceParser.parseArray("{\"foo\":1}", 0);
    assertEquals(0, r.getRecords().size());
    assertEquals(InvalidSource.Kind.NOT_JSON_ARRAY, r.getInvalid().get(0).getKind());
  }

  @Test public void nullAndEmptyHandled() {
    SourceParser.ParseResult r1 = SourceParser.parseArray(null, 0);
    SourceParser.ParseResult r2 = SourceParser.parseArray("", 0);
    assertEquals(0, r1.getRecords().size());
    assertEquals(0, r2.getRecords().size());
    assertFalse("空输入应报非法而不是崩", r1.getInvalid().isEmpty());
  }

  /** 缺少名称或 URL 时要容错成空串 / null，而不是抛异常。 */
  @Test public void missingFieldsTolerated() {
    SourceParser.ParseResult r = SourceParser.parseArray(
        "[{\"bookSourceUrl\":\"https://a.com\"}]", 0);
    assertEquals(1, r.getRecords().size());
    assertEquals("", r.getRecords().get(0).getName());
  }

  // ══════════════ 间接链接提取 ══════════════

  @Test public void extractsUrlFromCommonFields() {
    assertEquals("https://x.com/a.json",
        SourceParser.extractIndirectUrl("{\"url\":\"https://x.com/a.json\"}"));
    assertEquals("https://x.com/a.json",
        SourceParser.extractIndirectUrl("{\"downloadUrl\":\"https://x.com/a.json\"}"));
    assertEquals("https://x.com/a.json",
        SourceParser.extractIndirectUrl("{\"msg\":\"https://x.com/a.json\"}"));
  }

  /** 嵌套一层 data.url 也要能拿到。 */
  @Test public void extractsNestedUrl() {
    assertEquals("https://x.com/a.json",
        SourceParser.extractIndirectUrl("{\"data\":{\"url\":\"https://x.com/a.json\"}}"));
  }

  @Test public void extractReturnsNullForNonHttp() {
    assertNull(SourceParser.extractIndirectUrl("{\"url\":\"not a url\"}"));
    assertNull(SourceParser.extractIndirectUrl("{\"foo\":1}"));
    assertNull(SourceParser.extractIndirectUrl("plain text"));
    assertNull(SourceParser.extractIndirectUrl(null));
  }

  // ══════════════ YCK 页面链接发现 ══════════════

  @Test public void discoversJsonLinks() {
    String html = "<a href=\"/yuedu/shuyuan/json/abc.json\">源</a>";
    List<String> urls = SourceParser.discoverYckJsonUrls(html, "https://yck.test/");
    assertEquals(1, urls.size());
    assertTrue(urls.get(0).endsWith("/yuedu/shuyuan/json/abc.json"));
  }

  @Test public void discoversAbsoluteYckUrl() {
    String html = "<div>https://yck.test/yuedu/shuyuan/json/x.json</div>";
    List<String> urls = SourceParser.discoverYckJsonUrls(html, "https://yck.test/");
    assertEquals(1, urls.size());
  }

  /** 同一链接出现多次只保留一条。 */
  @Test public void deduplicatesLinks() {
    String html = "<a href=\"/yuedu/shuyuan/json/abc.json\"></a>"
        + "<a href=\"/yuedu/shuyuan/json/abc.json\"></a>";
    assertEquals(1, SourceParser.discoverYckJsonUrls(html, "https://yck.test/").size());
  }

  /** HTML 实体 &amp; 要先还原，否则查询串丢失。 */
  @Test public void decodesAmpersandEntity() {
    String html = "<a href=\"/yuedu/shuyuan/json/a.json?x=1&amp;y=2\"></a>";
    List<String> urls = SourceParser.discoverYckJsonUrls(html, "https://yck.test/");
    assertEquals(1, urls.size());
    assertTrue("查询串应保留，实际: " + urls.get(0), urls.get(0).contains("x=1"));
  }

  @Test public void nullHtmlReturnsEmpty() {
    assertTrue(SourceParser.discoverYckJsonUrls(null, "https://a.com/").isEmpty());
  }

  // ══════════════ unwrapJson 单元级 ══════════════

  @Test public void unwrapKeepsPlainArray() {
    assertEquals("[1,2]", SourceParser.unwrapJson("  [1,2]  "));
  }

  @Test public void unwrapPicksEarlierBracket() {
    // { 先出现但 [ 更早时以 [ 为准
    assertEquals("[1]", SourceParser.unwrapJson("[1]{\"a\":1}"));
  }

  @Test public void unwrapHandlesUnbalanced() {
    // 不平衡时退回「从起始括号到结尾」，至少不丢内容
    String out = SourceParser.unwrapJson("[1,2");
    assertTrue(out.startsWith("[1,2"));
  }
}