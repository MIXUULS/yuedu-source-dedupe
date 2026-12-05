package com.mina.yuedu;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 「一键处理」里把技术错误码翻译成人话的映射。
 *
 * <p>引擎输出的是「网站失效」「js失效」这种步骤名，普通用户看不懂。
 * 这里只做展示翻译，不改引擎原始输出（那是排障依据）。
 */
public class HumanReasonTest {

  @Test public void translatesEngineStepNames() {
    assertEquals("连不上站点", MainActivity.humanReason("网站失效"));
    assertEquals("搜不到书", MainActivity.humanReason("搜索失效"));
    assertEquals("页面打不开", MainActivity.humanReason("js失效"));
  }

  /** 组合原因逐段翻译，逗号保留。 */
  @Test public void translatesCombinedReasons() {
    String out = MainActivity.humanReason("网站失效,搜索失效");
    assertTrue(out.contains("连不上站点"));
    assertTrue(out.contains("搜不到书"));
    assertFalse("不该残留技术术语", out.contains("失效"));
  }

  /** 404 这类「站还在」的情况要明确告诉用户别删。 */
  @Test public void clarifies404MeansSiteAlive() {
    String out = MainActivity.humanReason("路径不存在（404，站点在线）");
    assertTrue(out.contains("站还在"));
  }

  @Test public void emptyBecomesFriendlyDefault() {
    assertEquals("连不上这个站", MainActivity.humanReason(null));
    assertEquals("连不上这个站", MainActivity.humanReason(""));
    assertEquals("连不上这个站", MainActivity.humanReason("   "));
  }

  /** 无法识别的文本原样返回，不能吞掉信息。 */
  @Test public void unknownTextPassesThrough() {
    assertEquals("某种新错误", MainActivity.humanReason("某种新错误"));
  }
}