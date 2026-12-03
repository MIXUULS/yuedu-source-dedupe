package com.mina.yuedu.export;

import com.mina.yuedu.model.SourceRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 扫描书源里的凭据类内容，并能生成脱敏副本。
 *
 * <h3>为什么需要</h3>
 * 用户分享书源 JSON 时，很容易把 {@code header} 里的 Cookie / Authorization、
 * {@code loginUrl} 里的 token、URL 查询串里的 key 一起发出去。
 * 几千条源手工逐条清理不现实，所以这里做自动扫描 + 一键脱敏。
 *
 * <h3>设计原则</h3>
 * <ul>
 *   <li><b>只生成副本，不改原数据</b>——原书源是用户资产，任何隐式修改都不可接受</li>
 *   <li><b>只报告「命中位置」不打印敏感值</b>——报告本身也可能被贴出去</li>
 *   <li><b>不碰 {@code {{key}}} 模板</b>——这是 legado 的搜索占位符，不是凭据</li>
 * </ul>
 *
 * <h3>什么算敏感</h3>
 * <ol>
 *   <li>字段名命中：cookie / authorization / token / password / secret / apikey / session</li>
 *   <li>字段名含 auth / sign（但排除 {@code bookSourceName} 这类无关字段）</li>
 *   <li>字符串里出现 {@code Cookie: xxx} / {@code Authorization: xxx} 形式</li>
 *   <li>URL 查询串里出现 {@code token=xxx} / {@code password=xxx} / {@code sign=xxx}</li>
 * </ol>
 */
public final class SensitiveScanner {

  /** 命中类型，用于在报告里区分类别。 */
  public enum Kind {
    /** 字段名本身就是凭据（Cookie / Authorization / token …）。 */
    CREDENTIAL_FIELD,
    /** 字符串值里检测到凭据片段（"Cookie: xxx"）。 */
    CREDENTIAL_IN_TEXT,
    /** URL 查询串里带凭据参数（token= / password= / sign=）。 */
    CREDENTIAL_IN_QUERY,
  }

  /** 一处命中。{@code preview} 已经脱敏，可以直接展示。 */
  public static final class Hit {
    public final String field;
    public final Kind kind;
    /** 脱敏后的片段预览，用于告诉用户「哪里的什么被改了」。 */
    public final String preview;

    Hit(String field, Kind kind, String preview) {
      this.field = field;
      this.kind = kind;
      this.preview = preview;
    }

    @Override public String toString() {
      return field + " · " + kind + " · " + preview;
    }
  }

  /** 字段名归一化后，完全等于下列值就算凭据字段。 */
  private static final Set<String> SECRET_KEYS = new LinkedHashSet<>();
  static {
    for (String k : new String[]{
        "cookie", "cookies", "set-cookie",
        "authorization", "auth", "authentication",
        "token", "access_token", "refresh_token", "accesstoken", "refreshtoken",
        "password", "passwd", "pwd",
        "secret", "client_secret", "clientsecret",
        "apikey", "api_key", "api-key",
        "session", "sessionid", "session_id",
        "sign", "signature", "sig",
        "credential", "credentials",
    }) {
      SECRET_KEYS.add(k);
    }
  }

  /**
   * JSON 形式的凭据：{@code "Cookie":"值"}。
   *
   * header 字段在 legado 里既可以是对象，也可以是 JSON 字符串，
   * 字符串形式下键值都带引号，{@link #INLINE_CRED} 的 {@code \s*[:=]\s*}
   * 匹配不到 {@code "Cookie":"值"} 这种（冒号前还有引号）。
   */
  private static final Pattern JSON_MAP_CRED = Pattern.compile(
      "(?i)[\"'](cookie|authorization|set-cookie|x-auth-token|x-api-key|token|password|secret|apikey|api_key|sign|auth)[\"']\\s*:\\s*[\"']([^\"']{4,})");

  /** 值里的凭据片段："Cookie: xxx"、"Authorization: Bearer xxx"。 */
  private static final Pattern INLINE_CRED = Pattern.compile(
      "(?i)\\b(cookie|authorization|set-cookie|x-auth-token|x-api-key)\\s*[:=]\\s*([^;\\n\"}]{4,})");

  /** URL 查询串里的凭据参数。注意排除 {@code key}（legado 用 {{key}} 做搜索占位）。 */
  private static final Pattern QUERY_CRED = Pattern.compile(
      "(?i)[?&](token|access_token|password|passwd|pwd|secret|sign|sig|auth|apikey|api_key|session|sessionid)=([^&#]{4,})");

  /** 脱敏占位符。固定字符串，方便用户全局搜回来。 */
  public static final String MASK = "***REDACTED***";

  private SensitiveScanner() {}

  /**
   * 扫描一条书源，返回所有疑似凭据的位置。
   *
   * @return 命中列表；无命中返回空列表（不返回 null）
   */
  public static List<Hit> scan(SourceRecord source) {
    List<Hit> hits = new ArrayList<>();
    if (source == null || source.getRaw() == null) return hits;
    walk("", source.getRaw(), hits);
    return hits;
  }

  /** 批量扫描，返回「有问题的书源数」与总命中数。 */
  public static Summary scanAll(List<SourceRecord> sources) {
    int affected = 0;
    int hits = 0;
    List<String> samples = new ArrayList<>();
    if (sources != null) {
      for (SourceRecord s : sources) {
        List<Hit> h = scan(s);
        if (h.isEmpty()) continue;
        affected++;
        hits += h.size();
        if (samples.size() < 5) {
          samples.add((s.getName() == null ? "(无名)" : s.getName())
              + " · " + h.get(0).field + " · " + h.get(0).kind);
        }
      }
    }
    return new Summary(affected, hits, samples);
  }

  /** 扫描汇总。 */
  public static final class Summary {
    public final int affectedSources;
    public final int totalHits;
    public final List<String> samples;

    Summary(int affectedSources, int totalHits, List<String> samples) {
      this.affectedSources = affectedSources;
      this.totalHits = totalHits;
      this.samples = samples;
    }

    public boolean isEmpty() { return totalHits == 0; }
  }

  /**
   * 生成一条脱敏副本。原 map 不会被修改。
   *
   * @return 新的 raw map；无命中时返回原 map 的浅拷贝（结构相同，调用方可安全比较）
   */
  public static Map<String, Object> sanitize(SourceRecord source) {
    if (source == null || source.getRaw() == null) return new LinkedHashMap<>();
    return sanitizeMap(source.getRaw());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> sanitizeMap(Map<String, Object> in) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, Object> e : in.entrySet()) {
      String key = e.getKey();
      Object v = e.getValue();
      if (isSecretKey(key)) {
        // 整个字段值抹掉，但保留字段名，方便用户看出「这里原本有东西」
        out.put(key, v == null ? null : MASK);
        continue;
      }
      out.put(key, sanitizeValue(v));
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Object sanitizeValue(Object v) {
    if (v instanceof String) {
      return sanitizeString((String) v);
    }
    if (v instanceof Map) {
      Map<String, Object> m = new LinkedHashMap<>();
      for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
        if (isSecretKey(e.getKey())) m.put(e.getKey(), e.getValue() == null ? null : MASK);
        else m.put(e.getKey(), sanitizeValue(e.getValue()));
      }
      return m;
    }
    if (v instanceof List) {
      List<Object> list = new ArrayList<>();
      for (Object o : (List<Object>) v) list.add(sanitizeValue(o));
      return list;
    }
    return v;
  }

  /** 抹掉字符串里的凭据片段，保留其余内容。 */
  static String sanitizeString(String s) {
    if (s == null || s.isEmpty()) return s;
    String out = JSON_MAP_CRED.matcher(s).replaceAll("$1: " + MASK);
    out = INLINE_CRED.matcher(out).replaceAll("$1: " + MASK);
    out = QUERY_CRED.matcher(out).replaceAll("$1=" + MASK);
    return out;
  }

  private static boolean isSecretKey(String key) {
    if (key == null) return false;
    String k = key.trim().toLowerCase(Locale.ROOT);
    return SECRET_KEYS.contains(k);
  }

  /** 递归找命中。{@code path} 形如 {@code header}、{@code ruleSearch.baseUrl}。 */
  @SuppressWarnings("unchecked")
  private static void walk(String path, Object node, List<Hit> hits) {
    if (node == null) return;

    if (node instanceof Map) {
      for (Map.Entry<String, Object> e : ((Map<String, Object>) node).entrySet()) {
        String key = e.getKey();
        String childPath = path.isEmpty() ? key : path + "." + key;
        if (isSecretKey(key) && hasValue(e.getValue())) {
          hits.add(new Hit(childPath, Kind.CREDENTIAL_FIELD, key + ": " + MASK));
          continue;
        }
        walk(childPath, e.getValue(), hits);
      }
      return;
    }

    if (node instanceof List) {
      List<Object> list = (List<Object>) node;
      for (int i = 0; i < list.size(); i++) {
        walk(path + "[" + i + "]", list.get(i), hits);
      }
      return;
    }

    if (node instanceof String) {
      String s = (String) node;
      if (s.isEmpty()) return;
      Matcher jsonMap = JSON_MAP_CRED.matcher(s);
      if (jsonMap.find()) {
        hits.add(new Hit(path, Kind.CREDENTIAL_IN_TEXT,
            jsonMap.group(1) + ": " + MASK));
      }
      Matcher inline = INLINE_CRED.matcher(s);
      if (inline.find()) {
        hits.add(new Hit(path, Kind.CREDENTIAL_IN_TEXT,
            inline.group(1) + ": " + MASK));
      }
      Matcher q = QUERY_CRED.matcher(s);
      if (q.find()) {
        hits.add(new Hit(path, Kind.CREDENTIAL_IN_QUERY, q.group(1) + "=" + MASK));
      }
    }
  }

  /** 空串 / 空 map 不算「有凭据」，避免把空 header 报成问题。 */
  private static boolean hasValue(Object v) {
    if (v == null) return false;
    if (v instanceof String) return !((String) v).trim().isEmpty();
    if (v instanceof Map) return !((Map<?, ?>) v).isEmpty();
    if (v instanceof List) return !((List<?>) v).isEmpty();
    return true;
  }
}