package com.mina.yuedu.core;

import com.mina.yuedu.model.SourceRecord;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 清理操作的撤销快照。
 *
 * <h3>为什么需要</h3>
 * 这个应用里所有清理动作都是<b>不可逆</b>的：移除站点已死的源、合并重定向组、
 * 批量删除选中项。用户一旦手滑（比如用了激进模式后又点了清理），
 * 只能回去重新找原始 JSON——而原始 JSON 往往早就删了或找不到了。
 *
 * <p>这里在每次清理<b>之前</b>存一份完整快照，出问题能一键退回。
 *
 * <h3>设计取舍</h3>
 * <ul>
 *   <li><b>只保留最近 {@value #MAX_SNAPSHOTS} 个</b>：书源可达数万条，
 *       无限保留会把手机存储吃满。超出的按时间从旧到新删</li>
 *   <li><b>GZIP + 每行一条 JSON</b>：与 {@link SessionStore} 保持同一种格式，
 *       万级书源压到几百 KB，写入也不占太多内存</li>
 *   <li><b>列表只读文件头</b>：目录里可能有 5 个几百 KB 的快照，
 *       列清单时不该把它们全解析一遍</li>
 *   <li><b>恢复前也要存快照</b>：否则「恢复」这个动作本身不可撤销，
 *       用户点错就回不去了</li>
 * </ul>
 */
public final class CleanSnapshotStore {

  /** 最多保留几个快照。5 个足够覆盖「连续几次误操作」，又不至于吃满存储。 */
  public static final int MAX_SNAPSHOTS = 5;

  private static final String DIR_NAME = "clean_snapshots";
  private static final String PREFIX = "snap_";
  private static final String SUFFIX = ".json.gz";

  /** 一个快照的元信息（不含书源本体，列表用）。 */
  public static final class Meta {
    public final File file;
    /** 创建时间（毫秒）。 */
    public final long at;
    /** 这次清理做了什么，直接可显示给用户。 */
    public final String reason;
    public final int localCount;
    public final int networkCount;

    Meta(File file, long at, String reason, int localCount, int networkCount) {
      this.file = file;
      this.at = at;
      this.reason = reason;
      this.localCount = localCount;
      this.networkCount = networkCount;
    }

    public int total() { return localCount + networkCount; }

    @Override public String toString() {
      return reason + " · " + total() + " 条";
    }
  }

  /** 读出来的快照内容。 */
  public static final class Snapshot {
    public final Meta meta;
    public final List<SourceRecord> local;
    public final List<SourceRecord> network;

    Snapshot(Meta meta, List<SourceRecord> local, List<SourceRecord> network) {
      this.meta = meta;
      this.local = local;
      this.network = network;
    }

    public int total() { return local.size() + network.size(); }
  }

  private final File dir;

  public CleanSnapshotStore(File filesDir) {
    this.dir = new File(filesDir, DIR_NAME);
  }

  /**
   * 保存一份快照。
   *
   * @param reason 这次清理做了什么（会显示给用户，写清楚点）
   * @return 保存成功的元信息；两批都为空时返回 null（没有东西可存）
   */
  public Meta save(String reason, List<SourceRecord> local, List<SourceRecord> network) throws IOException {
    int lc = local == null ? 0 : local.size();
    int nc = network == null ? 0 : network.size();
    if (lc + nc == 0) return null;

    if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建快照目录: " + dir);

    long at = System.currentTimeMillis();
    File target = new File(dir, PREFIX + at + SUFFIX);

    // 先写临时文件再改名：写到一半被杀进程时不会留下半个快照，
    // 而列表里出现一个打不开的文件比没有更糟。
    File tmp = new File(dir, target.getName() + ".tmp");
    Writer w = null;
    try {
      FileOutputStream fos = new FileOutputStream(tmp);
      w = new OutputStreamWriter(new GZIPOutputStream(fos), StandardCharsets.UTF_8);
      w.write("v=1\n");
      w.write("at=" + at + "\n");
      w.write("reason=" + safe(reason) + "\n");
      w.write("local=" + lc + "\n");
      w.write("network=" + nc + "\n");
      for (SourceRecord s : local) w.write("L" + MiniJson.stringify(recordMap(s)) + "\n");
      for (SourceRecord s : network) w.write("N" + MiniJson.stringify(recordMap(s)) + "\n");
      w.flush();
      w.close();
      w = null;
      if (!tmp.renameTo(target)) throw new IOException("快照改名失败");
    } finally {
      if (w != null) {
        try { w.close(); } catch (IOException ignored) {}
      }
      if (tmp.exists()) tmp.delete();
    }

    prune();
    return new Meta(target, at, reason, lc, nc);
  }

  /** 列出所有快照，按时间从新到旧。损坏的文件被跳过。 */
  public List<Meta> list() {
    List<Meta> out = new ArrayList<>();
    File[] files = dir.listFiles();
    if (files == null) return out;
    for (File f : files) {
      if (!f.getName().startsWith(PREFIX) || !f.getName().endsWith(SUFFIX)) continue;
      Meta m = readMeta(f);
      if (m != null) out.add(m);
    }
    // 新的在前
    Collections.sort(out, (a, b) -> Long.compare(b.at, a.at));
    return out;
  }

  /** 读取一份快照的全部内容。 */
  public Snapshot load(Meta meta) throws IOException {
    File f = meta.file;
    GZIPInputStream gz = new GZIPInputStream(new FileInputStream(f));
    BufferedReader r = new BufferedReader(new InputStreamReader(gz, StandardCharsets.UTF_8));
    List<SourceRecord> local = new ArrayList<>();
    List<SourceRecord> network = new ArrayList<>();
    try {
      String line;
      // 跳过表头 5 行（v/at/reason/local/network）
      int skip = 0;
      while (skip < 5 && (line = r.readLine()) != null) skip++;
      int order = 0;
      while ((line = r.readLine()) != null) {
        if (line.isEmpty()) continue;
        char tag = line.charAt(0);
        String json = line.substring(1);
        Object parsed;
        try {
          parsed = MiniJson.parse(json);
        } catch (Exception e) {
          continue;   // 单条坏了跳过，不整份丢弃
        }
        if (!(parsed instanceof Map)) continue;
        @SuppressWarnings("unchecked")
        Map<String, Object> raw = (Map<String, Object>) parsed;
        String name = strOf(raw.get("bookSourceName"));
        String url = strOf(raw.get("bookSourceUrl"));
        SourceRecord rec = new SourceRecord(order++, name == null ? "" : name, url, raw);
        if (tag == 'L') local.add(rec);
        else if (tag == 'N') network.add(rec);
      }
    } finally {
      try { r.close(); } catch (IOException ignored) {}
    }
    return new Snapshot(meta, local, network);
  }

  /** 删除一份快照。 */
  public boolean delete(Meta meta) {
    return meta != null && meta.file != null && meta.file.delete();
  }

  /** 清空所有快照。 */
  public void clear() {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) f.delete();
  }

  // ══════════════ 内部 ══════════════

  /** 超出上限时删掉最旧的。 */
  private void prune() {
    List<Meta> all = list();
    for (int i = MAX_SNAPSHOTS; i < all.size(); i++) {
      all.get(i).file.delete();
    }
  }

  /** 只读表头拿元信息，不解析书源本体。 */
  private Meta readMeta(File f) {
    GZIPInputStream gz = null;
    try {
      gz = new GZIPInputStream(new FileInputStream(f));
      BufferedReader r = new BufferedReader(new InputStreamReader(gz, StandardCharsets.UTF_8));
      long at = 0;
      String reason = "";
      int lc = 0;
      int nc = 0;
      for (int i = 0; i < 5; i++) {
        String line = r.readLine();
        if (line == null) break;
        if (line.startsWith("at=")) at = parseLong(line.substring(3), 0);
        else if (line.startsWith("reason=")) reason = line.substring(7);
        else if (line.startsWith("local=")) lc = (int) parseLong(line.substring(6), 0);
        else if (line.startsWith("network=")) nc = (int) parseLong(line.substring(8), 0);
      }
      if (at == 0) at = f.lastModified();
      return new Meta(f, at, reason, lc, nc);
    } catch (Exception e) {
      return null;   // 文件损坏，当作不存在
    } finally {
      if (gz != null) {
        try { gz.close(); } catch (IOException ignored) {}
      }
    }
  }

  private static long parseLong(String s, long def) {
    try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
  }

  private static String strOf(Object v) {
    return v == null ? null : String.valueOf(v);
  }

  /** 表头里的值不能带换行，否则会撑破「一行一个字段」的格式。 */
  private static String safe(String s) {
    if (s == null) return "";
    return s.replace('\n', ' ').replace('\r', ' ').trim();
  }

  /**
   * 把书源还原成可序列化的 map。
   *
   * <p>{@code SourceRecord.getRaw()} 本身就是原始 JSON 的 map，
   * 但要确保 name/url 与 map 里的一致——去重过程中可能只改了 record 的字段。
   */
  private static Map<String, Object> recordMap(SourceRecord s) {
    Map<String, Object> raw = new LinkedHashMap<>(s.getRaw());
    if (s.getName() != null) raw.put("bookSourceName", s.getName());
    if (s.getUrl() != null) raw.put("bookSourceUrl", s.getUrl());
    return raw;
  }
}