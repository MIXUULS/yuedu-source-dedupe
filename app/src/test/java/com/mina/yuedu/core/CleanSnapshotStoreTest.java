package com.mina.yuedu.core;

import com.mina.yuedu.model.SourceRecord;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * 清理撤销快照的测试。
 *
 * <p>这个功能存在的唯一理由是「误删能救回来」，所以测试重点全在
 * <b>能不能完整救回来</b>：
 * <ul>
 *   <li>书源内容（含规则字段）必须原样还原，不能只是条数对得上</li>
 *   <li>本地批与网络批不能混在一起——恢复后界面上的「本地 N / 网络 M」要一致</li>
 *   <li>超过上限要删最旧的，否则会把手机存储吃满</li>
 *   <li>损坏的快照不能让列表整个崩掉</li>
 * </ul>
 */
public class CleanSnapshotStoreTest {

  private File dir;
  private CleanSnapshotStore store;

  @Before public void setUp() throws Exception {
    dir = File.createTempFile("snap-test", "");
    assertTrue(dir.delete());
    assertTrue(dir.mkdirs());
    store = new CleanSnapshotStore(dir);
  }

  @After public void tearDown() {
    deleteRec(dir);
  }

  private static void deleteRec(File f) {
    if (f == null || !f.exists()) return;
    File[] kids = f.listFiles();
    if (kids != null) for (File k : kids) deleteRec(k);
    f.delete();
  }

  /** 造一条带完整规则的书源，用来验证字段还原。 */
  private static SourceRecord src(int order, String name, String url) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    raw.put("bookSourceGroup", "小说 书源");
    raw.put("searchUrl", url + "/s?q={{key}}");
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "class.list");
    ruleSearch.put("name", "tag.a@text");
    raw.put("ruleSearch", ruleSearch);
    return new SourceRecord(order, name, url, raw);
  }

  // ══════════════ 保存与读取 ══════════════

  /** 两批书源都能存下来并完整读回。 */
  @Test public void savesAndLoadsBothBuckets() throws Exception {
    List<SourceRecord> local = new ArrayList<>();
    local.add(src(0, "本地甲", "https://a.com"));
    local.add(src(1, "本地乙", "https://b.com"));
    List<SourceRecord> network = new ArrayList<>();
    network.add(src(2, "网络丙", "https://c.com"));

    CleanSnapshotStore.Meta meta = store.save("移除站点已死的源 12 条", local, network);
    assertNotNull("应有快照生成", meta);
    assertEquals(2, meta.localCount);
    assertEquals(1, meta.networkCount);
    assertEquals(3, meta.total());

    CleanSnapshotStore.Snapshot snap = store.load(meta);
    assertEquals("本地批条数应一致", 2, snap.local.size());
    assertEquals("网络批条数应一致", 1, snap.network.size());
    assertEquals("两批不能混在一起", 3, snap.total());

    assertEquals("本地甲", snap.local.get(0).getName());
    assertEquals("https://a.com", snap.local.get(0).getUrl());
    assertEquals("网络丙", snap.network.get(0).getName());
  }

  /** 书源的规则字段要原样还原，不能只剩名字和地址。 */
  @Test public void preservesRuleFields() throws Exception {
    List<SourceRecord> local = new ArrayList<>();
    local.add(src(0, "带规则", "https://a.com"));

    CleanSnapshotStore.Snapshot snap = store.load(
        store.save("测试", local, new ArrayList<SourceRecord>()));

    SourceRecord back = snap.local.get(0);
    assertEquals("小说 书源", back.rawString("bookSourceGroup"));
    assertEquals("https://a.com/s?q={{key}}", back.rawString("searchUrl"));
    Map<String, Object> rule = back.ruleMap("ruleSearch");
    assertEquals("规则字段丢了，恢复出来的书源就是废的",
        "class.list", rule.get("bookList"));
    assertEquals("tag.a@text", rule.get("name"));
  }

  /** 空输入不生成快照（没有东西可存）。 */
  @Test public void emptyInputProducesNoSnapshot() throws Exception {
    assertNull(store.save("空", new ArrayList<SourceRecord>(),
        new ArrayList<SourceRecord>()));
    assertNull(store.save("null", null, null));
    assertTrue("不该留下文件", store.list().isEmpty());
  }

  /** 只有一批有内容时也能存，另一批为空。 */
  @Test public void onlyOneBucketPopulatedWorks() throws Exception {
    List<SourceRecord> network = new ArrayList<>();
    network.add(src(0, "只有网络", "https://a.com"));

    CleanSnapshotStore.Meta meta = store.save("只清网络批", new ArrayList<SourceRecord>(), network);
    assertNotNull(meta);
    assertEquals(0, meta.localCount);
    assertEquals(1, meta.networkCount);

    CleanSnapshotStore.Snapshot snap = store.load(meta);
    assertTrue(snap.local.isEmpty());
    assertEquals(1, snap.network.size());
  }

  // ══════════════ 列表 ══════════════

  /** 列表按时间从新到旧，摘要字段正确。 */
  @Test public void listsNewestFirst() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));

    CleanSnapshotStore.Meta first = store.save("第一次清理", one, new ArrayList<SourceRecord>());
    Thread.sleep(5);   // 让时间戳不同
    CleanSnapshotStore.Meta second = store.save("第二次清理", one, new ArrayList<SourceRecord>());

    List<CleanSnapshotStore.Meta> list = store.list();
    assertEquals(2, list.size());
    assertEquals("最新的应在最前面", second.file.getName(), list.get(0).file.getName());
    assertEquals("第一次清理", list.get(1).reason);
    assertTrue(list.get(0).at >= first.at);
  }

  /** 列表只读表头，不解析书源本体——返回的条数来自表头即可。 */
  @Test public void listReportsCountsFromHeader() throws Exception {
    List<SourceRecord> local = new ArrayList<>();
    for (int i = 0; i < 50; i++) local.add(src(i, "源" + i, "https://s" + i + ".com"));

    store.save("批量清理", local, new ArrayList<SourceRecord>());
    List<CleanSnapshotStore.Meta> list = store.list();
    assertEquals(1, list.size());
    assertEquals("条数应来自表头", 50, list.get(0).localCount);
    assertEquals(50, list.get(0).total());
  }

  /** 目录不存在时列表返回空而不是抛异常。 */
  @Test public void listOnMissingDirReturnsEmpty() {
    CleanSnapshotStore fresh = new CleanSnapshotStore(new File(dir, "不存在的子目录"));
    assertTrue(fresh.list().isEmpty());
  }

  // ══════════════ 上限与清理 ══════════════

  /** 超过上限时自动删最旧的。 */
  @Test public void prunesOldestBeyondLimit() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));

    int extra = 2;
    int total = CleanSnapshotStore.MAX_SNAPSHOTS + extra;
    for (int i = 0; i < total; i++) {
      store.save("第 " + i + " 次", one, new ArrayList<SourceRecord>());
      Thread.sleep(3);
    }

    List<CleanSnapshotStore.Meta> list = store.list();
    assertEquals("应只保留上限个",
        CleanSnapshotStore.MAX_SNAPSHOTS, list.size());
    // 最新的那个一定还在
    assertEquals("第 " + (total - 1) + " 次", list.get(0).reason);
  }

  /** 删除单个快照。 */
  @Test public void deleteRemovesOneSnapshot() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));
    CleanSnapshotStore.Meta meta = store.save("要删的", one, new ArrayList<SourceRecord>());

    assertTrue(store.delete(meta));
    assertTrue(store.list().isEmpty());
    assertFalse(meta.file.exists());
  }

  /** 清空所有快照。 */
  @Test public void clearRemovesEverything() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));
    store.save("甲", one, new ArrayList<SourceRecord>());
    store.save("乙", one, new ArrayList<SourceRecord>());
    assertEquals(2, store.list().size());

    store.clear();
    assertTrue(store.list().isEmpty());
  }

  // ══════════════ 健壮性 ══════════════

  /** 损坏的快照文件被跳过，不影响其它快照列出。 */
  @Test public void corruptedFileIsSkipped() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));
    store.save("好的", one, new ArrayList<SourceRecord>());

    // 手写一个假 gzip（实际是垃圾字节）
    File bad = new File(new File(dir, "clean_snapshots"), "snap_9999999999999.json.gz");
    assertTrue(bad.getParentFile().exists());
    java.io.FileOutputStream fos = new java.io.FileOutputStream(bad);
    fos.write(new byte[]{1, 2, 3, 4, 5});
    fos.close();

    List<CleanSnapshotStore.Meta> list = store.list();
    assertEquals("坏文件应被跳过，好文件仍在", 1, list.size());
    assertEquals("好的", list.get(0).reason);
  }

  /** reason 里的换行被压平，不能撑破表头格式。 */
  @Test public void reasonNewlinesAreSquashed() throws Exception {
    List<SourceRecord> one = new ArrayList<>();
    one.add(src(0, "甲", "https://a.com"));
    store.save("第一行\n第二行\r\n第三行", one, new ArrayList<SourceRecord>());

    List<CleanSnapshotStore.Meta> list = store.list();
    assertEquals(1, list.size());
    assertFalse("表头不该被换行撑破", list.get(0).reason.contains("\n"));
    assertTrue("内容应还在", list.get(0).reason.contains("第一行"));
  }

  /** 中文与特殊字符原样还原。 */
  @Test public void chineseAndSpecialCharsRoundTrip() throws Exception {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "番茄小说（优++）🎃");
    raw.put("bookSourceUrl", "https://例子.测试/x#简体");
    raw.put("bookSourceComment", "up_date: 2025-08-19\n第二行注释");
    raw.put("searchUrl", "https://a.com/s?q={{key}}&x=1");
    List<SourceRecord> local = new ArrayList<>();
    local.add(new SourceRecord(0, "番茄小说（优++）🎃", "https://例子.测试/x#简体", raw));

    CleanSnapshotStore.Snapshot snap = store.load(
        store.save("中文测试", local, new ArrayList<SourceRecord>()));

    SourceRecord back = snap.local.get(0);
    assertEquals("番茄小说（优++）🎃", back.getName());
    assertEquals("https://例子.测试/x#简体", back.getUrl());
    assertEquals("注释里的换行应保留",
        "up_date: 2025-08-19\n第二行注释", back.rawString("bookSourceComment"));
    assertEquals("https://a.com/s?q={{key}}&x=1", back.rawString("searchUrl"));
  }

  /** 名字与 map 内的 bookSourceName 不一致时，以 record 的字段为准（去重可能只改了字段）。 */
  @Test public void recordFieldsWinOverRawMap() throws Exception {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "旧名");
    raw.put("bookSourceUrl", "https://old.com");
    SourceRecord r = new SourceRecord(0, "新名", "https://new.com", raw);

    List<SourceRecord> local = new ArrayList<>();
    local.add(r);
    CleanSnapshotStore.Snapshot snap = store.load(
        store.save("改名测试", local, new ArrayList<SourceRecord>()));

    SourceRecord back = snap.local.get(0);
    assertEquals("新名", back.getName());
    assertEquals("https://new.com", back.getUrl());
    assertEquals("map 里也应同步成新名", "新名", back.rawString("bookSourceName"));
    assertEquals("https://new.com", back.rawString("bookSourceUrl"));
  }

  /** 大数据量能存能读（模拟万级书源的压缩写入）。 */
  @Test public void handlesLargeBatch() throws Exception {
    List<SourceRecord> local = new ArrayList<>();
    for (int i = 0; i < 2000; i++) local.add(src(i, "源" + i, "https://s" + i + ".com"));

    CleanSnapshotStore.Meta meta = store.save("大批量", local, new ArrayList<SourceRecord>());
    assertEquals(2000, meta.localCount);
    assertTrue("应压缩存储，实际 " + meta.file.length() + " 字节",
        meta.file.length() < 2_000_000);

    CleanSnapshotStore.Snapshot snap = store.load(meta);
    assertEquals(2000, snap.local.size());
    assertEquals("源1999", snap.local.get(1999).getName());
  }
}