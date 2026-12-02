package com.mina.yuedu.check;

import com.mina.yuedu.model.SourceRecord;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SourceKindTest {
  @Test public void officialInts() {
    assertEquals(SourceKind.AUDIO, SourceKind.of(src("a", 1, null)));
    assertEquals(SourceKind.COMIC, SourceKind.of(src("a", 2, null)));
    assertEquals(SourceKind.FILE, SourceKind.of(src("a", 3, null)));
    assertEquals(SourceKind.VIDEO, SourceKind.of(src("a", 4, null)));
  }

  @Test public void defaultZeroIsNovelUnlessHint() {
    assertEquals(SourceKind.NOVEL, SourceKind.of(src("普通源", 0, null)));
    assertEquals(SourceKind.VIDEO, SourceKind.of(src("某某影视", 0, "视频")));
    assertEquals(SourceKind.COMIC, SourceKind.of(src("某某漫画", 0, null)));
    assertEquals(SourceKind.NOVEL, SourceKind.of(src("看起来像漫画", 0, "小说")));
  }

  @Test public void explicitTypeWinsOverName() {
    assertEquals(SourceKind.COMIC, SourceKind.of(src("小说站", 2, "小说")));
    assertEquals(SourceKind.AUDIO, SourceKind.of(src("某某漫画", 1, null)));
    assertEquals(SourceKind.VIDEO, SourceKind.of(src("普通源", "video", null)));
  }

  @Test public void filterKeepsOnlySelectedKinds() {
    List<SourceRecord> all = java.util.Arrays.asList(
        src("普通小说", 0, null),
        src("某漫", 2, null),
        src("某影", 4, null));
    Map<SourceKind, Integer> counts = SourceKind.counts(all);
    assertEquals(Integer.valueOf(1), counts.get(SourceKind.NOVEL));
    assertEquals(Integer.valueOf(1), counts.get(SourceKind.COMIC));
    assertEquals(Integer.valueOf(1), counts.get(SourceKind.VIDEO));
    List<SourceRecord> novels = SourceKind.filter(all, java.util.Collections.singleton(SourceKind.NOVEL));
    assertEquals(1, novels.size());
    assertEquals("普通小说", novels.get(0).getName());
    assertEquals(0, SourceKind.filter(all, java.util.Collections.<SourceKind>emptySet()).size());
  }

  @Test public void contentFailGroupMatchesKind() {
    assertEquals("正文失效", SourceKind.NOVEL.contentFailGroup());
    assertEquals("图片失效", SourceKind.COMIC.contentFailGroup());
    assertEquals("播放失效", SourceKind.VIDEO.contentFailGroup());
    assertEquals("音频失效", SourceKind.AUDIO.contentFailGroup());
    assertEquals("下载失效", SourceKind.FILE.contentFailGroup());
  }

  private static SourceRecord src(String name, Object type, String group) {
    Map<String, Object> raw = new LinkedHashMap<String, Object>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", "https://example.com");
    if (type != null) raw.put("bookSourceType", type);
    if (group != null) raw.put("bookSourceGroup", group);
    return new SourceRecord(0, name, "https://example.com", raw);
  }

  // ---------- Issue #1：type=2 是「图片」不是「漫画」 ----------

  /**
   * bookSourceType=2 表示图片，视频/图集也会标 2。
   * 分组名明确写「视频」时应判为视频，而不是漫画。
   */
  @Test public void imageTypeWithVideoHintIsVideo() {
    assertEquals("type=2 + 视频分组应判视频",
        SourceKind.VIDEO, SourceKind.of(src("某站", 2, "视频源")));
  }

  /** 书源名里写影视的，同样按视频处理。 */
  @Test public void imageTypeWithVideoNameIsVideo() {
    assertEquals(SourceKind.VIDEO, SourceKind.of(src("某某影视", 2, null)));
  }

  /** 音频线索优先于图片。 */
  @Test public void imageTypeWithAudioHintIsAudio() {
    assertEquals(SourceKind.AUDIO, SourceKind.of(src("某站", 2, "有声书")));
  }

  /** 没有明确媒体线索时，图片仍按漫画（保持原有默认）。 */
  @Test public void imageTypeWithoutHintStaysComic() {
    assertEquals(SourceKind.COMIC, SourceKind.of(src("某图集站", 2, null)));
  }

  /** 「小说」是泛称，不足以推翻 type=2 的图片判定。 */
  @Test public void novelHintDoesNotOverrideImageType() {
    assertEquals("分组写小说但类型是图片，仍应按图片处理",
        SourceKind.COMIC, SourceKind.of(src("小说站", 2, "小说")));
  }

  // ---------- 关键词扩充后的边界（避免泛词误判） ----------

  /** 同时含「漫画」和「阅读」时，应按漫画（具体形态优先于泛称）。 */
  @Test public void comicBeatsGenericReadingWord() {
    assertEquals(SourceKind.COMIC, SourceKind.of(src("番茄阅读漫画", 0, null)));
  }

  /** 「动漫」归视频（番剧），不是漫画。 */
  @Test public void animeGoesToVideo() {
    assertEquals(SourceKind.VIDEO, SourceKind.of(src("某动漫站", 0, null)));
  }

  /** 「听书」识别为音频。 */
  @Test public void audiobookKeyword() {
    assertEquals(SourceKind.AUDIO, SourceKind.of(src("某某听书", 0, null)));
  }

  /** 「网盘」识别为文件。 */
  @Test public void netdiskGoesToFile() {
    assertEquals(SourceKind.FILE, SourceKind.of(src("某网盘资源", 0, null)));
  }

  /** 只写「阅读」的按小说处理。 */
  @Test public void genericReadingIsNovel() {
    assertEquals(SourceKind.NOVEL, SourceKind.of(src("某某阅读", 0, null)));
  }
}