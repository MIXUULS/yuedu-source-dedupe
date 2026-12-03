package com.mina.yuedu.network;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * {@link FetchManager.QueueState} 的并发状态机测试。
 *
 * <p>这个类是整个解析流水线的调度中枢：多个 worker 线程并发调 {@code takeNext()} 取 URL，
 * 下载完成后调 {@code downloadDone()} 释放槽位，解析在另一个串行队列里异步进行。
 * 它出错的表现不是崩溃，而是「解析到一半就停了，剩余 URL 悄悄丢失」——用户很难察觉。
 *
 * <h3>覆盖的真实事故</h3>
 * <p>{@code downloadDone()} 的注释记录过一次事故：如果等解析完成才释放并发槽位，
 * 解析积压时 {@code takeNext()} 会因 {@code inFlight >= limit} 返回 null，
 * worker 误以为「队列取空了」而提前退出，剩余 URL 全部丢失。
 * 所以这里专门验证「下载一结束就释放槽位」这一语义。
 */
public class FetchQueueStateTest {

  private static FetchManager.QueueState state(int limit, List<String>... buckets) {
    Deque<List<String>> q = new ArrayDeque<>();
    for (List<String> b : buckets) q.addLast(new ArrayList<>(b));
    return new FetchManager.QueueState(q, limit);
  }

  // ══════════════ 基本取用顺序 ══════════════

  /** 按桶顺序依次取完所有 URL。 */
  @Test public void takesAllUrlsInBucketOrder() {
    FetchManager.QueueState s = state(10, Arrays.asList("a1", "a2"), Arrays.asList("b1"), Arrays.asList("c1", "c2"));

    List<String> got = new ArrayList<>();
    String u;
    while ((u = s.takeNext()) != null) got.add(u);

    assertEquals(Arrays.asList("a1", "a2", "b1", "c1", "c2"), got);
    assertEquals("总数应为 5", 5, s.progress().getTotal());
  }

  /** 空桶被跳过，不会让 takeNext 提前返回 null。 */
  @Test public void skipsEmptyBuckets() {
    FetchManager.QueueState s = state(10,
        new ArrayList<String>(),
        Arrays.asList("a1"),
        new ArrayList<String>(),
        Arrays.asList("b1"));

    assertEquals("a1", s.takeNext());
    assertEquals("b1", s.takeNext());
    assertNull(s.takeNext());
  }

  /** 队列取空后持续返回 null，不会抛异常。 */
  @Test public void returnsNullWhenExhausted() {
    FetchManager.QueueState s = state(5, Arrays.asList("only"));
    assertEquals("only", s.takeNext());
    assertNull(s.takeNext());
    assertNull("重复取空应仍返回 null", s.takeNext());
  }

  // ══════════════ 并发上限 ══════════════

  /** 达到并发上限后 takeNext 返回 null（worker 靠这个判断「暂时没活」）。 */
  @Test public void respectsConcurrencyLimit() {
    FetchManager.QueueState s = state(2, Arrays.asList("a", "b", "c"));

    assertNotNull(s.takeNext());
    assertNotNull(s.takeNext());
    assertNull("并发已满时应返回 null", s.takeNext());

    s.downloadDone();
    assertNotNull("释放一个槽位后应能继续取", s.takeNext());
  }

  /**
   * **核心事故回归**：下载结束立即释放槽位，即使解析还没完成。
   *
   * <p>如果实现改成「解析完成后才释放」，那么在解析积压时，
   * 这里的第 3 次 takeNext 会返回 null，模拟 worker 退出、剩余 URL 丢失。
   */
  @Test public void downloadDoneFreesSlotBeforeParsing() {
    FetchManager.QueueState s = state(1, Arrays.asList("u1", "u2", "u3"));

    assertEquals("u1", s.takeNext());
    // 模拟：下载完成，但解析还没开始（串行队列里排队）
    s.downloadDone();
    assertEquals("u2", s.takeNext());
    s.downloadDone();
    assertEquals("u3", s.takeNext());
    s.downloadDone();

    assertNull("全部取完", s.takeNext());
  }

  /** downloadDone 多调用不会让 inFlight 变负数、进而突破并发上限。 */
  @Test public void extraDownloadDoneDoesNotGoNegative() {
    FetchManager.QueueState s = state(1, Arrays.asList("a", "b"));
    s.takeNext();
    s.downloadDone();
    s.downloadDone();   // 多余调用
    s.downloadDone();   // 多余调用

    // 若 inFlight 变成负数，并发限制就会失效
    assertNotNull(s.takeNext());
    assertNull("并发上限应仍为 1", s.takeNext());
  }

  // ══════════════ 完成计数 ══════════════

  /** 成功与失败分别计数，sources 累加解析出的书源数。 */
  @Test public void completeCountsSuccessAndFailure() {
    FetchManager.QueueState s = state(4, Arrays.asList("a", "b", "c"));
    s.takeNext(); s.takeNext(); s.takeNext();

    s.complete(true, 10);
    s.complete(true, 5);
    s.complete(false, 0);

    FetchProgress p = s.progress();
    assertEquals(3, p.getCompleted());
    assertEquals(2, p.getSucceeded());
    assertEquals(1, p.getFailed());
    assertEquals("sources 应累加", 15, p.getDiscoveredSources());
  }

  /** 负数 count 被夹到 0，不能把总书源数减下去。 */
  @Test public void negativeCountIsClamped() {
    FetchManager.QueueState s = state(2, Arrays.asList("a"));
    s.takeNext();
    s.complete(true, -5);
    assertEquals("负数应夹到 0", 0, s.progress().getDiscoveredSources());
  }

  // ══════════════ 完成判定 ══════════════

  /** 所有 URL 都 complete 后才算完成。 */
  @Test public void doneOnlyAfterAllCompleted() {
    FetchManager.QueueState s = state(4, Arrays.asList("a", "b"));
    assertFalse("刚开始不应完成", s.isDone());

    s.takeNext(); s.complete(true, 1);
    assertFalse("还有一条没完成", s.isDone());

    s.takeNext(); s.complete(true, 1);
    assertTrue("全部完成", s.isDone());
  }

  /**
   * 取消后：还有在途任务时不算完成；在途清空后算完成。
   *
   * <p>这样取消不会让界面立刻显示「完成」，而是等正在下载的那几个收尾。
   */
  @Test public void cancelWaitsForInFlight() {
    FetchManager.QueueState s = state(2, Arrays.asList("a", "b", "c"));
    s.takeNext();
    s.takeNext();

    s.cancel(false);
    assertTrue("已取消", s.isCancelled());
    assertFalse("还有 2 个在途，不应算完成", s.isDone());

    s.downloadDone();
    assertFalse("还剩 1 个在途", s.isDone());

    s.downloadDone();
    assertTrue("在途清空且已取消 → 完成", s.isDone());
  }

  // ══════════════ 取消行为 ══════════════

  /** 取消后 takeNext 立即返回 null，不再取新任务。 */
  @Test public void cancelStopsTakingNewWork() {
    FetchManager.QueueState s = state(4, Arrays.asList("a", "b", "c"));
    assertEquals("a", s.takeNext());

    s.cancel(true);
    assertNull("取消后不应再取任务", s.takeNext());
  }

  /** cancel(keepLoaded) 的两个取值都能正确读回，供调用方决定是否保留已加载数据。 */
  @Test public void cancelRecordsKeepLoadedFlag() {
    FetchManager.QueueState keep = state(2, Arrays.asList("a"));
    keep.cancel(true);
    assertTrue("keepLoaded=true 应保留已加载数据", keep.shouldKeepLoaded());

    FetchManager.QueueState drop = state(2, Arrays.asList("a"));
    drop.cancel(false);
    assertFalse("keepLoaded=false 应丢弃", drop.shouldKeepLoaded());
  }

  /** 未取消时 shouldKeepLoaded 默认 false。 */
  @Test public void keepLoadedDefaultsFalse() {
    assertFalse(state(2, Arrays.asList("a")).shouldKeepLoaded());
  }

  // ══════════════ 下载进度 ══════════════

  /** 设置下载中 → 累加字节 → 清除，三态取值正确。 */
  @Test public void downloadProgressTracksBytes() {
    FetchManager.QueueState s = state(2, Arrays.asList("a"));
    s.takeNext();

    s.setDownloading("https://a.com/big.json", 1000);
    FetchProgress p1 = s.progress();
    assertEquals("https://a.com/big.json", p1.getCurrentUrl());
    assertEquals(0, p1.getDownloadedBytes());
    assertEquals(1000, p1.getTotalBytes());

    s.addDownloaded(300);
    s.addDownloaded(200);
    assertEquals("字节应累加", 500, s.progress().getDownloadedBytes());

    s.clearDownloading();
    FetchProgress p2 = s.progress();
    assertNull("清除后无当前 URL", p2.getCurrentUrl());
    assertEquals("-1 表示总大小未知", -1, p2.getTotalBytes());
    assertEquals(0, p2.getSpeedBytesPerSec());
  }

  /** 没有下载中任务时 addDownloaded 不应累加（避免串到下一个文件）。 */
  @Test public void addDownloadedIgnoredWhenIdle() {
    FetchManager.QueueState s = state(2, Arrays.asList("a"));
    s.addDownloaded(999);
    assertEquals(0, s.progress().getDownloadedBytes());
  }

  /** progress() 反映当前并发度。 */
  @Test public void progressReportsActiveDownloads() {
    FetchManager.QueueState s = state(3, Arrays.asList("a", "b", "c"));
    s.takeNext();
    s.takeNext();
    assertEquals("应有 2 个在途", 2, s.progress().getActiveDownloads());

    s.downloadDone();
    assertEquals(1, s.progress().getActiveDownloads());
  }

  /** 运行标记：未完成时为 true，完成后为 false。 */
  @Test public void runningFlagFollowsDone() {
    FetchManager.QueueState s = state(4, Arrays.asList("a"));
    assertTrue(s.progress().isRunning());

    s.takeNext();
    s.complete(true, 1);
    assertFalse("完成后 running 应为 false", s.progress().isRunning());
  }

  // ══════════════ 真并发 ══════════════

  /**
   * 多线程并发取用：总数守恒、无重复、无遗漏。
   *
   * <p>这是对 {@code synchronized} 覆盖是否完整的检验：如果 takeNext/donateDone
   * 之间出现竞态，就会出现同一个 URL 被两个 worker 取到，或某个 URL 永远取不到。
   */
  @Test public void concurrentTakeNextHasNoDuplicatesOrLosses() throws Exception {
    int perBucket = 50;
    int buckets = 4;
    List<List<String>> input = new ArrayList<>();
    for (int b = 0; b < buckets; b++) {
      List<String> bucket = new ArrayList<>();
      for (int i = 0; i < perBucket; i++) bucket.add("b" + b + "-" + i);
      input.add(bucket);
    }
    Deque<List<String>> q = new ArrayDeque<>(input);
    FetchManager.QueueState s = new FetchManager.QueueState(q, 4);

    int expected = perBucket * buckets;
    List<String> taken = Collections.synchronizedList(new ArrayList<String>());
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(4);
    AtomicInteger errors = new AtomicInteger();

    for (int w = 0; w < 4; w++) {
      new Thread(() -> {
        try {
          start.await();
          String u;
          while ((u = s.takeNext()) != null) {
            taken.add(u);
            s.downloadDone();
          }
        } catch (Throwable e) {
          errors.incrementAndGet();
        } finally {
          done.countDown();
        }
      }, "worker").start();
    }
    start.countDown();
    assertTrue("worker 应在 5 秒内跑完", done.await(5, TimeUnit.SECONDS));

    assertEquals("不应有多线程异常", 0, errors.get());
    assertEquals("总数应守恒", expected, taken.size());
    assertEquals("不应有重复取用", expected, new java.util.HashSet<>(taken).size());
  }
}