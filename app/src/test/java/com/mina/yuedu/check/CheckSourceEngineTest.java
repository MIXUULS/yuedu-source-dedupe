package com.mina.yuedu.check;

import com.mina.yuedu.model.SourceRecord;
import org.junit.Test;

import java.net.Proxy;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/** 校验流程通过可控探测器做端到端逻辑测试，不访问真实网络。 */
public class CheckSourceEngineTest {

  private static SourceRecord source(String url) {
    Map<String, Object> raw = new LinkedHashMap<>();
    raw.put("bookSourceName", "测试源");
    raw.put("bookSourceUrl", url);
    raw.put("searchUrl", url + "/search?q={{key}}");
    raw.put("ruleSearch", Collections.singletonMap("bookList", "body"));
    raw.put("ruleBookInfo", Collections.singletonMap("tocUrl", "/toc"));
    raw.put("ruleToc", Collections.singletonMap("chapterList", "body"));
    raw.put("ruleContent", Collections.singletonMap("content", "body"));
    return new SourceRecord(0, "测试源", url, raw);
  }

  private static CheckSourceSettings settings() {
    CheckSourceSettings settings = new CheckSourceSettings();
    settings.timeoutSeconds = 5;
    return settings;
  }

  private static final class FakeProbe implements CheckSourceEngine.Probe {
    interface Handler {
      HttpProbe.Response response(AnalyzeUrlLite req) throws Exception;
    }

    final Handler handler;
    final List<String> requests = new CopyOnWriteArrayList<>();
    FakeProbe(Handler handler) { this.handler = handler; }

    @Override public HttpProbe.Response fetch(AnalyzeUrlLite req, Map<String, String> headers, int timeoutMs) throws Exception {
      requests.add(req.url);
      return handler.response(req);
    }

    @Override public HttpProbe.Response fetch(AnalyzeUrlLite req, Map<String, String> headers, int timeoutMs, Proxy proxy) throws Exception {
      requests.add(req.url);
      return handler.response(req);
    }

    @Override public void cancelAll() {}
  }

  private static HttpProbe.Response ok(String url, String body) {
    return new HttpProbe.Response(200, body, url, 1);
  }

  private static HttpProbe.Response successfulResponse(AnalyzeUrlLite req) throws Exception {
    String path = new URL(req.url).getPath();
    if ("/search".equals(path)) {
      return ok(req.url, "<html><a href='/book/1'>一本书</a></html>");
    }
    if ("/book/1".equals(path)) {
      return ok(req.url, repeat("书籍详情页面内容。", 12));
    }
    if ("/toc".equals(path)) {
      return ok(req.url, "<html><a href='/chapter/1'>第一章</a></html>");
    }
    if ("/chapter/1".equals(path)) {
      return ok(req.url, repeat("这是用于校验的章节正文内容。", 8));
    }
    return ok(req.url, "站点首页");
  }

  private static String repeat(String s, int n) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < n; i++) out.append(s);
    return out.toString();
  }

  private static boolean isRoot(AnalyzeUrlLite req) throws Exception {
    String path = new URL(req.url).getPath();
    return path.isEmpty() || "/".equals(path);
  }

  @Test public void allFiveStepsPassAndCallbacksStayConsistent() {
    FakeProbe probe = new FakeProbe(CheckSourceEngineTest::successfulResponse);
    CheckSourceEngine engine = new CheckSourceEngine(1, probe);
    List<CheckSourceResult> items = new ArrayList<>();
    List<Integer> progress = new ArrayList<>();
    List<CheckSourceResult> finished = new ArrayList<>();

    engine.checkAll(Collections.singletonList(source("https://example.test")), settings(),
        new CheckSourceEngine.Listener() {
          @Override public void onProgress(int done, int total, String name) {
            assertEquals(1, total);
            progress.add(done);
          }
          @Override public void onItem(CheckSourceResult result) { items.add(result); }
          @Override public void onFinished(List<CheckSourceResult> results) { finished.addAll(results); }
        });

    assertEquals(1, items.size());
    assertEquals(CheckSourceResult.Status.SUCCESS, items.get(0).status);
    assertEquals(1, finished.size());
    assertEquals(Collections.singletonList(1), progress);
    assertTrue(items.get(0).succeededSteps.contains("搜索"));
    assertTrue(items.get(0).succeededSteps.contains("发现"));
    assertTrue(items.get(0).succeededSteps.contains("详情"));
    assertTrue(items.get(0).succeededSteps.contains("目录"));
    assertTrue(items.get(0).succeededSteps.contains("正文"));
    assertEquals("base + search + info + toc + content",
        5, probe.requests.size());
  }

  @Test public void http403IsReportedAsAliveInsteadOfDead() {
    FakeProbe probe = new FakeProbe(req -> {
      if (isRoot(req)) {
        return new HttpProbe.Response(403, "", req.url, 1);
      }
      return ok(req.url, "<html><a href='/book/1'>一本书</a></html>");
    });
    CheckSourceSettings settings = settings();
    settings.checkDiscovery = false;
    settings.checkInfo = false;
    settings.checkCategory = false;
    settings.checkContent = false;

    List<CheckSourceResult> finished = new ArrayList<>();
    new CheckSourceEngine(1, probe).checkAll(
        Collections.singletonList(source("https://example.test")), settings,
        listener(finished));

    assertEquals(1, finished.size());
    assertEquals(CheckSourceResult.Status.FAILED, finished.get(0).status);
    assertTrue(finished.get(0).groups.contains("站点拒绝访问（403，可能反爬）"));
    assertEquals(UsabilityBuckets.Level.SITE_ALIVE,
        UsabilityBuckets.classify(finished.get(0)));
  }

  @Test public void dnsFailureIsReportedAsDeadWhileOtherStepsCanStillRun() {
    FakeProbe probe = new FakeProbe(req -> {
      if (isRoot(req)) throw new UnknownHostException("missing host");
      return ok(req.url, "<html><a href='/book/1'>一本书</a></html>");
    });
    CheckSourceSettings settings = settings();
    settings.checkDiscovery = false;
    settings.checkInfo = false;
    settings.checkCategory = false;
    settings.checkContent = false;
    List<CheckSourceResult> finished = new ArrayList<>();

    new CheckSourceEngine(1, probe).checkAll(
        Collections.singletonList(source("https://example.test")), settings,
        listener(finished));

    assertEquals(1, finished.size());
    assertTrue(finished.get(0).groups.contains("网站失效"));
    assertEquals(UsabilityBuckets.Level.SITE_DEAD,
        UsabilityBuckets.classify(finished.get(0)));
  }

  @Test public void emptyInputFinishesWithEmptyResults() {
    FakeProbe probe = new FakeProbe(CheckSourceEngineTest::successfulResponse);
    List<CheckSourceResult> finished = new ArrayList<>();

    new CheckSourceEngine(1, probe).checkAll(
        Collections.<SourceRecord>emptyList(), settings(), listener(finished));

    assertTrue(finished.isEmpty());
    assertTrue(probe.requests.isEmpty());
  }

  private static CheckSourceEngine.Listener listener(List<CheckSourceResult> finished) {
    return new CheckSourceEngine.Listener() {
      @Override public void onProgress(int done, int total, String name) {}
      @Override public void onItem(CheckSourceResult result) {}
      @Override public void onFinished(List<CheckSourceResult> results) { finished.addAll(results); }
    };
  }
}
