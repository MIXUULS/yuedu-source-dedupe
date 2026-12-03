package com.mina.yuedu.core;

import com.mina.yuedu.model.DedupeMode;
import com.mina.yuedu.model.DedupeResult;
import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 几个纯逻辑小工具的测试。
 *
 * <p>它们单独看不起眼，但都在主流程里起作用：名称清洗影响去重与导出分组，
 * 摘要文案影响用户对「结果是否完整」的判断。
 */
public class SmallHelpersTest {

  // ══════════════ NameCleaner ══════════════

  /** 名称为 null 时原样返回 null，不能变成空串（下游用它判断「没有名称」）。 */
  @Test public void nameCleanerKeepsNull() {
    assertNull(NameCleaner.clean(null));
  }

  /** 零宽字符（ZWSP/ZWNJ/ZWJ/BOM）必须去掉，否则同名判断会被骗过。 */
  @Test public void nameCleanerStripsZeroWidth() {
    assertEquals("abc", NameCleaner.clean("a\u200Bb\u200Dc"));
    assertEquals("abc", NameCleaner.clean("\uFEFFabc"));
  }

  /** 常见 emoji 装饰被移除。 */
  @Test public void nameCleanerStripsEmoji() {
    assertEquals("书源", NameCleaner.clean("📚书源🔥"));
    assertEquals("书源", NameCleaner.clean("☀书源★"));
  }

  /** 全角空格、不间断空格归一成普通空格并 trim。 */
  @Test public void nameCleanerNormalizesSpaces() {
    assertEquals("a b", NameCleaner.clean("a\u3000b"));
    assertEquals("a b", NameCleaner.clean("a\u00A0b"));
    assertEquals("a b", NameCleaner.clean("  a   b  "));
  }

  /** 中文内容本身不受影响。 */
  @Test public void nameCleanerKeepsChinese() {
    assertEquals("番茄小说", NameCleaner.clean("番茄小说"));
  }

  // ══════════════ ResultSummary ══════════════

  private static DedupeResult result(int original, int retained) {
    List<SourceRecord> kept = new ArrayList<>();
    for (int i = 0; i < retained; i++) {
      Map<String, Object> raw = new LinkedHashMap<>();
      raw.put("bookSourceName", "源" + i);
      raw.put("bookSourceUrl", "https://s" + i + ".com");
      kept.add(new SourceRecord(i, "源" + i, "https://s" + i + ".com", raw));
    }
    return new DedupeResult(original, kept, Collections.emptyList(), Collections.emptyList());
  }

  @Test public void summaryContainsModeAndCounts() {
    String s = ResultSummary.format(DedupeMode.STANDARD, 100, 200, result(300, 250), false);
    assertTrue("应含模式名，实际: " + s, s.contains("标准"));
    assertTrue("应含本地数，实际: " + s, s.contains("100"));
    assertTrue("应含网络数，实际: " + s, s.contains("200"));
  }

  /** 结果不完整时要有明显标记，否则用户会以为去重跑完了。 */
  @Test public void partialResultIsMarked() {
    String s = ResultSummary.format(DedupeMode.STANDARD, 1, 1, result(2, 1), true);
    assertTrue("不完整结果应带标记，实际: " + s, s.contains("不完整"));
  }

  @Test public void completeResultHasNoPartialMark() {
    String s = ResultSummary.format(DedupeMode.STANDARD, 1, 1, result(2, 1), false);
    assertFalse("完整结果不应带不完整标记，实际: " + s, s.contains("不完整"));
  }

  // ══════════════ ParseRequestDecision ══════════════

  @Test public void runsWhenLocalSourcesExist() {
    assertTrue(ParseRequestDecision.shouldRun(1, 0));
  }

  @Test public void runsWhenUrlsExist() {
    assertTrue(ParseRequestDecision.shouldRun(0, 1));
  }

  @Test public void runsWhenBothExist() {
    assertTrue(ParseRequestDecision.shouldRun(5, 3));
  }

  /** 什么都没有时不该发起解析（否则弹「请选择文件或输入地址」）。 */
  @Test public void doesNotRunWhenNothingProvided() {
    assertFalse(ParseRequestDecision.shouldRun(0, 0));
  }

  // ══════════════ OperationMode ══════════════

  /** 运行期间改选模式，不影响本次运行的结果模式。 */
  @Test public void resultModeFrozenWhileRunning() {
    OperationMode m = new OperationMode(DedupeMode.STANDARD);
    m.select(DedupeMode.STRICT);
    // 还没 start，result 仍是初始值
    assertEquals("未 start 前 result 应保持初始值",
        DedupeMode.STANDARD, m.resultMode());

    m.start();
    assertEquals("start 后 result 应是当时选中的模式",
        DedupeMode.STRICT, m.resultMode());

    // 运行中改选，result 不应变
    m.select(DedupeMode.AGGRESSIVE);
    assertEquals("运行中改选不应影响本次结果",
        DedupeMode.STRICT, m.resultMode());
    assertEquals("但 selected 应已更新",
        DedupeMode.AGGRESSIVE, m.selectedMode());
  }

  @Test public void initialValuesMatch() {
    OperationMode m = new OperationMode(DedupeMode.NAME);
    assertEquals(DedupeMode.NAME, m.selectedMode());
    assertEquals(DedupeMode.NAME, m.resultMode());
  }
}