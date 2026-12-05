package com.mina.yuedu;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import com.mina.yuedu.check.SourceKind;
import com.mina.yuedu.model.DedupeResult;
import com.mina.yuedu.model.SourceRecord;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 主界面最近 UI 改动的 Robolectric 回归测试。
 *
 * 这些测试只观察真实 Activity 的视图、对话框和 PopupMenu，不启动网络请求。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityUiRegressionTest {

  private MainActivity activity;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    context.getSharedPreferences("main", Context.MODE_PRIVATE).edit().clear().commit();
    context.getSharedPreferences("check", Context.MODE_PRIVATE).edit().clear().commit();
    new File(context.getFilesDir(), "session.gz").delete();
    activity = Robolectric.buildActivity(MainActivity.class).setup().get();
    ShadowDialog.getShownDialogs().clear();
  }

  @After
  public void tearDown() {
    if (activity != null && !activity.isFinishing()) {
      activity.finish();
    }
  }

  @Test
  public void settingsHeader_togglesSettingsBoxAndChevron() {
    View settingsBox = activity.findViewById(R.id.boxSettings);
    View settingsHeader = activity.findViewById(R.id.rowSettingsHeader);
    TextView chevron = activity.findViewById(R.id.tvSettingsChevron);

    assertEquals(View.GONE, settingsBox.getVisibility());
    assertEquals("▾", chevron.getText().toString());

    settingsHeader.performClick();
    assertEquals(View.VISIBLE, settingsBox.getVisibility());
    assertEquals("▴", chevron.getText().toString());

    settingsHeader.performClick();
    assertEquals(View.GONE, settingsBox.getVisibility());
    assertEquals("▾", chevron.getText().toString());
  }

  @Test
  public void settingsSummary_containsModeAndConcurrency() {
    TextView summary = activity.findViewById(R.id.tvSettingsSummary);
    String text = summary.getText() == null ? "" : summary.getText().toString();

    assertTrue("设置摘要不应为空", !text.trim().isEmpty());
    assertTrue("设置摘要应包含模式名：标准，实际为 " + text, text.contains("标准"));
    assertTrue("设置摘要应包含并发，实际为 " + text, text.contains("并发"));
  }

  @Test
  public void moreChecksButton_showsBothCheckOptions() {
    activity.findViewById(R.id.btnMoreChecks).performClick();
    ShadowLooper.idleMainLooper();

    Dialog dialog = latestDialog();
    assertNotNull("点击更多检测后应出现对话框", dialog);
    String text = collectText(dialog.getWindow() == null ? null : dialog.getWindow().getDecorView());
    assertTrue("菜单中应有重定向同站，实际为：" + text, text.contains("重定向同站"));
    assertTrue("菜单中应有内容相似，实际为：" + text, text.contains("内容相似"));
  }

  @Test
  public void kindExportResult_showsCollapsedHeaderAndExpands() throws Exception {
    View kindExport = activity.findViewById(R.id.boxKindExport);
    View kindSwitches = activity.findViewById(R.id.boxKindSwitches);
    View kindHeader = activity.findViewById(R.id.rowKindExportHeader);
    TextView summary = activity.findViewById(R.id.tvKindExportSummary);

    assertEquals(View.GONE, kindExport.getVisibility());
    assertEquals(View.GONE, kindSwitches.getVisibility());

    List<SourceRecord> retained = new ArrayList<>();
    retained.add(source(0, "小说源", "https://novel.example"));
    retained.add(source(1, "漫画源", "https://comic.example", 2));
    setObjectField("result", new DedupeResult(
        retained.size(), retained, Collections.emptyList(), Collections.emptyList()));
    invokePrivate("renderKindExportSwitches");

    assertEquals(View.VISIBLE, kindExport.getVisibility());
    assertEquals(View.GONE, kindSwitches.getVisibility());
    assertTrue("导出范围摘要不应为空",
        summary.getText() != null && !summary.getText().toString().trim().isEmpty());

    kindHeader.performClick();
    assertEquals(View.VISIBLE, kindSwitches.getVisibility());
  }

  @Test
  public void exportMenu_containsThreeSubmenus() throws Exception {
    invokePrivate("showExportMenu");

    PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
    assertNotNull("showExportMenu 应创建 PopupMenu", popup);
    android.view.Menu menu = popup.getMenu();

    int submenuCount = 0;
    boolean hasExport = false;
    boolean hasClean = false;
    boolean hasAnalyze = false;
    for (int i = 0; i < menu.size(); i++) {
      android.view.MenuItem item = menu.getItem(i);
      if (!item.hasSubMenu()) continue;
      submenuCount++;
      String title = item.getTitle() == null ? "" : item.getTitle().toString();
      hasExport |= "导出书源".equals(title);
      hasClean |= "清理".equals(title);
      hasAnalyze |= "分析".equals(title);
    }

    assertEquals("导出菜单应有 3 个子菜单", 3, submenuCount);
    assertTrue("应有导出书源子菜单", hasExport);
    assertTrue("应有清理子菜单", hasClean);
    assertTrue("应有分析子菜单", hasAnalyze);
  }

  /**
   * 字段冲突审计的 UI 入口：应弹出对话框并列出问题类型。
   *
   * <p>没有真机也能验证的关键点：
   * <ul>
   *   <li>入口方法不崩溃</li>
   *   <li>无冲突时给「未发现问题」而不是空白弹窗</li>
   *   <li>有冲突时概览里出现对应类型名</li>
   * </ul>
   */
  @Test
  public void conflictAudit_reportsCleanAndProblemCases() throws Exception {
    // 1. 没有去重结果时要给提示，不能崩
    setObjectField("result", null);
    invokePrivate("showConflictAudit");
    // 只提示 toast，不应弹对话框
    assertTrue("没有结果时不该弹对话框，实际弹了", latestDialog() == null);

    // 2. 正常书源 → 应弹「未发现字段冲突」
    List<SourceRecord> clean = new ArrayList<>();
    clean.add(source(0, "正常甲", "https://a.example"));
    clean.add(source(1, "正常乙", "https://b.example"));
    setObjectField("result", new DedupeResult(
        clean.size(), clean, Collections.emptyList(), Collections.emptyList()));
    invokePrivate("showConflictAudit");

    Dialog cleanDialog = latestDialog();
    assertNotNull("正常书源也应给出审计结果", cleanDialog);
    String cleanText = collectText(cleanDialog.getWindow().getDecorView());
    assertTrue("应说明未发现冲突，实际: " + cleanText,
        cleanText.contains("未发现") || cleanText.contains("未发现字段冲突"));

    // 3. 有冲突 → 概览里出现类型名
    ShadowDialog.getShownDialogs().clear();
    List<SourceRecord> dirty = new ArrayList<>();
    dirty.add(source(0, "同名站", "https://c.example"));
    dirty.add(source(1, "同名站", "https://d.example"));   // 同名不同站
    setObjectField("result", new DedupeResult(
        dirty.size(), dirty, Collections.emptyList(), Collections.emptyList()));
    invokePrivate("showConflictAudit");

    Dialog dirtyDialog = latestDialog();
    assertNotNull("有冲突时应弹对话框", dirtyDialog);
    String dirtyText = collectText(dirtyDialog.getWindow().getDecorView());
    assertTrue("概览应出现「同名不同站」，实际: " + dirtyText,
        dirtyText.contains("同名不同站"));
    assertTrue("概览应说明后果，实际: " + dirtyText, dirtyText.contains("同名源"));
  }

  /**
   * 撤销清理的 UI 入口：没有快照时给说明，不弹空列表。
   */
  @Test
  public void restoreSnapshots_explainsWhenEmpty() throws Exception {
    // 清掉可能存在的快照目录
    java.io.File snapDir = new java.io.File(
        ApplicationProvider.getApplicationContext().getFilesDir(), "clean_snapshots");
    if (snapDir.exists()) {
      java.io.File[] kids = snapDir.listFiles();
      if (kids != null) for (java.io.File k : kids) k.delete();
    }

    invokePrivate("showRestoreSnapshots");

    Dialog d = latestDialog();
    assertNotNull("没有快照时也应弹说明对话框", d);
    String text = collectText(d.getWindow().getDecorView());
    assertTrue("应说明还没有快照，实际: " + text,
        text.contains("还没有清理快照"));
  }

  /**
   * 清理后统计必须同步刷新。
   *
   * <p>踩过的真机 bug：移除站点已死的源之后，校验统计更新了，
   * 但顶部「有效」还显示删除前的数字，两个数字自相矛盾，
   * 用户会以为清理没生效。这个测试锁住 refreshDedupeStats 的行为。
   */
  @Test
  public void refreshDedupeStats_updatesAllTiles() throws Exception {
    // 造 3 条，删掉 2 条：tileKept 应变成 1
    List<SourceRecord> all = new ArrayList<>();
    all.add(source(0, "留甲", "https://a.example"));
    all.add(source(1, "删乙", "https://b.example"));
    all.add(source(2, "删丙", "https://c.example"));

    List<SourceRecord> kept = new ArrayList<>();
    kept.add(all.get(0));
    setObjectField("result", new DedupeResult(
        all.size(), kept, Collections.emptyList(), Collections.emptyList()));

    invokePrivate("refreshDedupeStats");

    assertEquals("有效数应反映 retained 大小", "1", statText(R.id.tileKept));
    assertEquals("原始数应保持 3", "3", statText(R.id.tileOriginal));
    assertEquals("重复数应为 0", "0", statText(R.id.tileDup));
  }

  /** 读某个统计 tile 上的数字文本。 */
  private String statText(int tileId) {
    View tile = activity.findViewById(tileId);
    assertNotNull("找不到统计卡片", tile);
    TextView value = tile.findViewById(R.id.tvStatValue);
    assertNotNull("统计卡片里没有 tvStatValue", value);
    return String.valueOf(value.getText()).trim();
  }

  /**
   * 清空必须删掉会话文件。
   *
   * <p>真机 bug：清空后重启，书源全回来了。原因是 persistSessionAsync 在
   * 「两批都空」时会早退（不写空文件），所以旧的 session.gz 没被覆盖，
   * 冷启动恢复又把清空前的数据读了回来。
   */
  @Test
  public void clearAll_deletesSessionFile() throws Exception {
    java.io.File sessionFile = new java.io.File(
        ApplicationProvider.getApplicationContext().getFilesDir(), "session.gz");
    // 伪造一个会话文件，模拟「有旧数据」
    java.io.FileOutputStream fos = new java.io.FileOutputStream(sessionFile);
    fos.write(new byte[]{0x1f, (byte) 0x8b, 1, 2, 3});
    fos.close();
    assertTrue("前置条件：会话文件应存在", sessionFile.exists());

    invokePrivate("clearAll");

    assertTrue("清空后会话文件必须被删除，否则重启会复活书源", !sessionFile.exists());
  }

  /**
   * 一键处理卡片的三种状态切换。
   *
   * <p>这是给「不懂技术、只想一键清理」的用户准备的入口，
   * 状态机必须干净：空闲 → 运行 → 结果，不能同时显示两块。
   */
  @Test
  public void oneClickCard_switchesBetweenThreeStates() throws Exception {
    View idle = activity.findViewById(R.id.boxOneClickIdle);
    View running = activity.findViewById(R.id.boxOneClickRunning);
    View result = activity.findViewById(R.id.boxOneClickResult);

    // 初始：只显示空闲态
    assertEquals(View.VISIBLE, idle.getVisibility());
    assertEquals(View.GONE, running.getVisibility());
    assertEquals(View.GONE, result.getVisibility());

    // 切到运行态
    invokePrivate("showOneClickRunning", new Class[]{String.class, String.class, int.class},
        "正在去重…", "共 10 条", 0);
    assertEquals(View.GONE, idle.getVisibility());
    assertEquals(View.VISIBLE, running.getVisibility());
    assertEquals(View.GONE, result.getVisibility());

    // 切到结果态
    invokePrivateNoArg("setOneClickState", new Class[]{int.class}, 2);
    assertEquals(View.GONE, idle.getVisibility());
    assertEquals(View.GONE, running.getVisibility());
    assertEquals(View.VISIBLE, result.getVisibility());

    // 退回空闲
    invokePrivate("resetOneClickIdle");
    assertEquals(View.VISIBLE, idle.getVisibility());
    assertEquals(View.GONE, running.getVisibility());
    assertEquals(View.GONE, result.getVisibility());
  }

  /** 没导入任何书源时点一键处理：应只提示，不进入运行态。 */
  @Test
  public void oneClick_withoutSources_staysIdle() throws Exception {
    // 清空数据
    invokePrivate("clearAll");

    invokePrivate("startOneClick");
    ShadowLooper.idleMainLooper();

    assertEquals("没有书源时应停在空闲态",
        View.VISIBLE, activity.findViewById(R.id.boxOneClickIdle).getVisibility());
    assertEquals("不该进入运行态",
        View.GONE, activity.findViewById(R.id.boxOneClickRunning).getVisibility());
  }

  /**
   * YCK 页「已收集 N 条 → 去重」浮条：收集到 URL 才显示，数量正确。
   *
   * <p>优化点：原来在 YCK 里收完书源要手动切回去重页再点解析，
   * 现在收集到就浮出这条，一键直达。
   */
  @Test
  public void yckCollectBar_showsCountAndHidesWhenEmpty() throws Exception {
    // 浮条是代码动态创建的，没有 XML id，用反射拿私有字段
    java.lang.reflect.Field barField = MainActivity.class.getDeclaredField("yckCollectBar");
    barField.setAccessible(true);
    android.view.View barView = (android.view.View) barField.get(activity);
    assertNotNull("YCK 浮条应已创建", barView);

    // 输入框为空 → 隐藏
    invokePrivate("refreshYckCollectBar");
    assertEquals("没有收集时应隐藏", android.view.View.GONE, barView.getVisibility());

    // 填入两个 URL → 显示且计数为 2
    android.widget.EditText et = activity.findViewById(R.id.etUrls);
    et.setText("https://a.example/x.json\nhttps://b.example/y.json");
    invokePrivate("refreshYckCollectBar");
    assertEquals("有收集时应显示", android.view.View.VISIBLE, barView.getVisibility());

    java.lang.reflect.Field textField = MainActivity.class.getDeclaredField("yckCollectText");
    textField.setAccessible(true);
    android.widget.TextView tv = (android.widget.TextView) textField.get(activity);
    assertTrue("应显示已收集 2 条，实际: " + tv.getText(), String.valueOf(tv.getText()).contains("2"));
  }

  private Dialog latestDialog() {
    List<Dialog> dialogs = ShadowDialog.getShownDialogs();
    if (dialogs == null || dialogs.isEmpty()) return null;
    return dialogs.get(dialogs.size() - 1);
  }

  private static String collectText(View root) {
    if (root == null) return "";
    StringBuilder out = new StringBuilder();
    if (root instanceof TextView) {
      CharSequence text = ((TextView) root).getText();
      if (text != null) out.append(text).append('\n');
    }
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        out.append(collectText(group.getChildAt(i)));
      }
    }
    return out.toString();
  }

  private static SourceRecord source(int order, String name, String url) {
    return source(order, name, url, null);
  }

  private static SourceRecord source(int order, String name, String url, Integer type) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", name);
    raw.put("bookSourceUrl", url);
    raw.put("searchUrl", url + "/s?q={{key}}");
    Map<String, Object> ruleSearch = new LinkedHashMap<>();
    ruleSearch.put("bookList", "body");
    raw.put("ruleSearch", ruleSearch);
    if (type != null) raw.put("bookSourceType", type);
    return new SourceRecord(order, name, url, raw);
  }

  private void invokePrivate(String name, Class<?>[] types, Object... args) throws Exception {
    java.lang.reflect.Method m = MainActivity.class.getDeclaredMethod(name, types);
    m.setAccessible(true);
    m.invoke(activity, args);
  }

  private void invokePrivateNoArg(String name, Class<?>[] types, Object... args) throws Exception {
    java.lang.reflect.Method m = MainActivity.class.getDeclaredMethod(name, types);
    m.setAccessible(true);
    m.invoke(activity, args);
  }

  private void invokePrivate(String name) throws Exception {
    java.lang.reflect.Method method = MainActivity.class.getDeclaredMethod(name);
    method.setAccessible(true);
    method.invoke(activity);
  }

  private void setObjectField(String name, Object value) throws Exception {
    java.lang.reflect.Field field = MainActivity.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(activity, value);
  }
}
